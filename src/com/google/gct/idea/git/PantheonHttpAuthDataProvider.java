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
package com.google.gct.idea.git;

import com.google.api.client.repackaged.com.google.common.base.Strings;
import com.google.gct.login.CredentialedUser;
import com.google.gct.login.GoogleLogin;
import com.intellij.util.AuthData;
import git4idea.jgit.GitHttpAuthDataProvider;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;

/**
 * Provides credential information for urls pointing to Google's cloud source.
 */
public class PantheonHttpAuthDataProvider implements GitHttpAuthDataProvider {
  private static final String GOOGLE_URL = "http://source.developers.google.com";
  @Nullable
  @Override
  public AuthData getAuthData(@NotNull String url) {
    if (GOOGLE_URL.equalsIgnoreCase(url)) {
      CredentialedUser activeUser = GoogleLogin.getInstance().getActiveUser();
      if (activeUser != null) {
        try {
          return new AuthData(activeUser.getEmail(), activeUser.getGoogleLoginState().fetchAccessToken());
        }
        catch(IOException ex) {
        }
      }
    }
    return null;
  }

  @Override
  public void forgetPassword(@NotNull String url) {
    // TODO
  }
}
