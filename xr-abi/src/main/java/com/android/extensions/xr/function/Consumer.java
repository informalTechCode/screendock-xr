// SPDX-License-Identifier: MIT
package com.android.extensions.xr.function;

/** Compile-only declaration of the callback method supplied by the installed XR platform. */
public interface Consumer<T> {
    void accept(T value);
}
