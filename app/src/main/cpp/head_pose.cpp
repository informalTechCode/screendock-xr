// SPDX-License-Identifier: MIT
#include <android/log.h>
#include <jni.h>
#include <math.h>
#include <pthread.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

#define XR_USE_PLATFORM_ANDROID
#define XR_USE_TIMESPEC
#include <openxr/openxr.h>
#include <openxr/openxr_platform.h>

namespace {
// XR_ANDROID_unbounded_reference_space v1 was published after the 1.1.49 core headers.
constexpr XrReferenceSpaceType kAndroidUnbounded = static_cast<XrReferenceSpaceType>(1000467000);
constexpr const char* kExtensions[] = {
    XR_KHR_ANDROID_CREATE_INSTANCE_EXTENSION_NAME,
    XR_KHR_CONVERT_TIMESPEC_TIME_EXTENSION_NAME,
    XR_MND_HEADLESS_EXTENSION_NAME,
    "XR_ANDROID_unbounded_reference_space",
};

bool succeeded(const char* operation, XrResult result) {
    if (result == XR_SUCCESS) return true;
    __android_log_print(ANDROID_LOG_WARN, "ScreenDockHeadPose", "%s returned %d", operation, result);
    return false;
}

// Loader 1.1.49 retains the supplied jobject for runtime discovery. Keep one process-wide
// global reference to the Application. The session retains its own Activity only until close.
pthread_mutex_t loaderMutex = PTHREAD_MUTEX_INITIALIZER;
jobject loaderContext = nullptr;

bool initializeLoader(JNIEnv* env, JavaVM* vm, jobject activity) {
    pthread_mutex_lock(&loaderMutex);
    if (loaderContext == nullptr) {
        jclass type = env->GetObjectClass(activity);
        jmethodID getContext = type == nullptr ? nullptr : env->GetMethodID(
                type, "getApplicationContext", "()Landroid/content/Context;");
        jobject context = getContext == nullptr ? nullptr : env->CallObjectMethod(activity, getContext);
        jobject retained = context == nullptr ? nullptr : env->NewGlobalRef(context);
        if (retained != nullptr) {
            PFN_xrInitializeLoaderKHR initialize = nullptr;
            XrLoaderInitInfoAndroidKHR info{};
            info.type = XR_TYPE_LOADER_INIT_INFO_ANDROID_KHR;
            info.applicationVM = vm;
            info.applicationContext = retained;
            if (succeeded("get loader initialization", xrGetInstanceProcAddr(XR_NULL_HANDLE,
                    "xrInitializeLoaderKHR", reinterpret_cast<PFN_xrVoidFunction*>(&initialize))) &&
                    initialize != nullptr && succeeded("initialize loader", initialize(
                            reinterpret_cast<const XrLoaderInitInfoBaseHeaderKHR*>(&info)))) {
                loaderContext = retained;
            } else {
                env->DeleteGlobalRef(retained);
            }
        }
    }
    const bool initialized = loaderContext != nullptr;
    pthread_mutex_unlock(&loaderMutex);
    return initialized;
}

struct HeadSession {
    jobject activity;
    XrInstance instance;
    XrSession session;
    XrSpace world;
    XrSpace view;
    PFN_xrConvertTimespecTimeToTimeKHR convertTime;
    bool running;
    bool lost;
};

void closeSession(JNIEnv* env, HeadSession* head) {
    if (head == nullptr) return;
    if (head->view != XR_NULL_HANDLE) xrDestroySpace(head->view);
    if (head->world != XR_NULL_HANDLE) xrDestroySpace(head->world);
    if (head->session != XR_NULL_HANDLE) xrDestroySession(head->session);
    if (head->instance != XR_NULL_HANDLE) xrDestroyInstance(head->instance);
    if (head->activity != nullptr) env->DeleteGlobalRef(head->activity);
    free(head);
}

bool createSpace(XrSession session, XrReferenceSpaceType type, XrSpace* space) {
    XrReferenceSpaceCreateInfo info{};
    info.type = XR_TYPE_REFERENCE_SPACE_CREATE_INFO;
    info.referenceSpaceType = type;
    info.poseInReferenceSpace.orientation.w = 1;
    return succeeded("create reference space", xrCreateReferenceSpace(session, &info, space));
}

bool createSession(HeadSession* head, JavaVM* vm) {
    XrInstanceCreateInfoAndroidKHR android{};
    android.type = XR_TYPE_INSTANCE_CREATE_INFO_ANDROID_KHR;
    android.applicationVM = vm;
    android.applicationActivity = head->activity;
    XrInstanceCreateInfo instance{};
    instance.type = XR_TYPE_INSTANCE_CREATE_INFO;
    instance.next = &android;
    strcpy(instance.applicationInfo.applicationName, "ScreenDock XR");
    instance.applicationInfo.apiVersion = XR_MAKE_VERSION(1, 0, 0);
    instance.enabledExtensionCount = sizeof(kExtensions) / sizeof(kExtensions[0]);
    instance.enabledExtensionNames = kExtensions;
    if (!succeeded("create headless instance", xrCreateInstance(&instance, &head->instance))) return false;
    if (!succeeded("get clock conversion", xrGetInstanceProcAddr(head->instance,
            "xrConvertTimespecTimeToTimeKHR", reinterpret_cast<PFN_xrVoidFunction*>(&head->convertTime))) ||
            head->convertTime == nullptr) return false;

    XrSystemGetInfo system{};
    system.type = XR_TYPE_SYSTEM_GET_INFO;
    system.formFactor = XR_FORM_FACTOR_HEAD_MOUNTED_DISPLAY;
    XrSessionCreateInfo session{};
    session.type = XR_TYPE_SESSION_CREATE_INFO;
    if (!succeeded("get headset system", xrGetSystem(head->instance, &system, &session.systemId))) return false;
    return succeeded("create headless session", xrCreateSession(head->instance, &session, &head->session)) &&
            createSpace(head->session, kAndroidUnbounded, &head->world) &&
            createSpace(head->session, XR_REFERENCE_SPACE_TYPE_VIEW, &head->view);
}

void pollSession(HeadSession* head) {
    while (!head->lost) {
        XrEventDataBuffer event{};
        event.type = XR_TYPE_EVENT_DATA_BUFFER;
        const XrResult result = xrPollEvent(head->instance, &event);
        if (result == XR_EVENT_UNAVAILABLE) return;
        if (!succeeded("poll session", result) || event.type == XR_TYPE_EVENT_DATA_INSTANCE_LOSS_PENDING) {
            head->lost = true;
            return;
        }
        if (event.type != XR_TYPE_EVENT_DATA_SESSION_STATE_CHANGED) continue;
        const auto* changed = reinterpret_cast<const XrEventDataSessionStateChanged*>(&event);
        if (changed->session != head->session) continue;
        switch (changed->state) {
            case XR_SESSION_STATE_READY: {
                XrSessionBeginInfo begin{};
                begin.type = XR_TYPE_SESSION_BEGIN_INFO;
                begin.primaryViewConfigurationType = XR_VIEW_CONFIGURATION_TYPE_PRIMARY_STEREO;
                head->running = succeeded("begin headless session", xrBeginSession(head->session, &begin));
                head->lost = !head->running;
                break;
            }
            case XR_SESSION_STATE_STOPPING:
                if (head->running) head->lost = !succeeded("end headless session", xrEndSession(head->session));
                head->running = false;
                break;
            case XR_SESSION_STATE_LOSS_PENDING:
            case XR_SESSION_STATE_EXITING:
                head->lost = true;
                break;
            default:
                break;
        }
    }
}
}  // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_io_github_informaltechcode_quietview_workspace_NativeHeadPose_open(JNIEnv* env, jobject, jobject activity) {
    JavaVM* vm = nullptr;
    if (activity == nullptr || env->GetJavaVM(&vm) != JNI_OK || !initializeLoader(env, vm, activity)) return 0;
    auto* head = static_cast<HeadSession*>(calloc(1, sizeof(HeadSession)));
    if (head == nullptr) return 0;
    head->activity = env->NewGlobalRef(activity);
    if (head->activity == nullptr || !createSession(head, vm)) {
        closeSession(env, head);
        return 0;
    }
    return reinterpret_cast<jlong>(head);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_io_github_informaltechcode_quietview_workspace_NativeHeadPose_poll(JNIEnv*, jobject, jlong handle) {
    auto* head = reinterpret_cast<HeadSession*>(handle);
    if (head == nullptr) return JNI_FALSE;
    pollSession(head);
    return !head->lost;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_io_github_informaltechcode_quietview_workspace_NativeHeadPose_read(
        JNIEnv* env, jobject, jlong handle, jfloatArray out) {
    auto* head = reinterpret_cast<HeadSession*>(handle);
    if (head == nullptr || out == nullptr || env->GetArrayLength(out) < 7) return JNI_FALSE;
    pollSession(head);
    if (head->lost || !head->running) return JNI_FALSE;
    timespec now{};
    XrTime time = 0;
    if (clock_gettime(CLOCK_MONOTONIC, &now) != 0 ||
            head->convertTime(head->instance, &now, &time) != XR_SUCCESS) return JNI_FALSE;
    XrSpaceLocation location{};
    location.type = XR_TYPE_SPACE_LOCATION;
    // A runtime may infer position on a 3DoF headset. Accept a valid estimate, but
    // require a currently tracked orientation before replacing the row's forward target.
    constexpr XrSpaceLocationFlags required = XR_SPACE_LOCATION_ORIENTATION_VALID_BIT |
            XR_SPACE_LOCATION_ORIENTATION_TRACKED_BIT | XR_SPACE_LOCATION_POSITION_VALID_BIT;
    if (xrLocateSpace(head->view, head->world, time, &location) != XR_SUCCESS ||
            (location.locationFlags & required) != required) return JNI_FALSE;
    const auto& p = location.pose.position;
    const auto& q = location.pose.orientation;
    const jfloat values[] = {p.x, p.y, p.z, q.x, q.y, q.z, q.w};
    for (float value : values) if (!isfinite(value)) return JNI_FALSE;
    const float norm = q.x*q.x + q.y*q.y + q.z*q.z + q.w*q.w;
    if (fabsf(norm - 1.0f) > .01f) return JNI_FALSE;
    env->SetFloatArrayRegion(out, 0, 7, values);
    return !env->ExceptionCheck();
}

extern "C" JNIEXPORT void JNICALL
Java_io_github_informaltechcode_quietview_workspace_NativeHeadPose_close(JNIEnv* env, jobject, jlong handle) {
    closeSession(env, reinterpret_cast<HeadSession*>(handle));
}
