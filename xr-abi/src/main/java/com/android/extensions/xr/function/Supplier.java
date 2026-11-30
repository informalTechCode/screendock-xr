// SPDX-License-Identifier: MIT
package com.android.extensions.xr.function;

/** Compile-only declaration of the supplier method supplied by the installed XR platform. */
public interface Supplier<T> {
    T get();
}
