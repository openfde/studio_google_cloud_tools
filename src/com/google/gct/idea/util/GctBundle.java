/*
 * Copyright (C) 2014 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.google.gct.idea.util;

import com.intellij.CommonBundle;
import com.intellij.util.containers.HashMap;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.PropertyKey;

import java.lang.ref.Reference;
import java.lang.ref.SoftReference;
import java.util.Map;
import java.util.ResourceBundle;

/**
 * Bundle class to get cloud tools messages from resources/messages
 */
public class GctBundle {
  private static final String SAMPLES = "messages.SamplesBundle";
  private static Map<String, Reference<ResourceBundle>> ourBundles = new HashMap<String, Reference<ResourceBundle>>();

  private static ResourceBundle getBundle(String key) {
    ResourceBundle bundle = com.intellij.reference.SoftReference.dereference(ourBundles.get(key));
    if (bundle == null) {
      bundle = ResourceBundle.getBundle(key);
      ourBundles.put(key, new SoftReference<ResourceBundle>(bundle));
    }
    return bundle;
  }

  private GctBundle() {
  }

  public static String samplesMsg(@NotNull @PropertyKey(resourceBundle = SAMPLES) String key, @NotNull Object... params) {
    return CommonBundle.message(getBundle(SAMPLES), key, params);
  }

  //To add another type of bundle here
  //public static String NEWTYPEMsg(@NotNull @PropertyKey(resourceBundle = NEWTYPE) String key, @NotNull Object... params) {
  //  return CommonBundle.message(getBundle(NEWTYPE), key, params);
  //}
}
