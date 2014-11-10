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
import com.google.gct.idea.elysium.SelectUserDialog;
import com.google.gct.login.CredentialedUser;
import com.google.gct.login.GoogleLogin;
import com.intellij.ide.DataManager;
import com.intellij.ide.util.PropertiesComponent;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.wm.ex.WindowManagerEx;
import com.intellij.util.AuthData;
import git4idea.jgit.GitHttpAuthDataProvider;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.*;
import java.awt.*;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;

/**
 * Provides credential information for urls pointing to Google's cloud source.
 */
public class PantheonHttpAuthDataProvider implements GitHttpAuthDataProvider {
  private static final Logger LOG = Logger.getInstance(PantheonHttpAuthDataProvider.class);

  public static final String GOOGLE_URL = "https://source.developers.google.com";
  public static final String GCP_USER = "com.google.gct.idea.git.username";
  private static final String GOOGLE_URL_ALT = "http://source.developers.google.com";

  private String mySelectedUser;
  private boolean myChooseManualLogin;

  @Nullable
  @Override
  public AuthData getAuthData(@NotNull String url) {
    final Project currentProject = getCurrentProject();
    if ( (currentProject != null || Context.CURRENT_CONTEXT != null)
        && isUrlGCP(url)) {
      Context currentContext = Context.CURRENT_CONTEXT; //always prefer context over project setting.
      String userEmail = currentContext != null ? currentContext.myUserName : null;

      if (Strings.isNullOrEmpty(userEmail) && currentProject != null) {
        userEmail =  PropertiesComponent.getInstance(currentProject).getValue(GCP_USER, "");
      }
      CredentialedUser targetUser = getUserFromEmail(userEmail);

      if (targetUser == null) {
        try {
          //show a dialog allowing the user to select a login.  (new project recognized)
          SwingUtilities.invokeAndWait(new Runnable() {
            @Override
            public void run() {
              SelectUserDialog dialog = new SelectUserDialog(currentProject, "Choose a Google Login to perform this action.");
              dialog.show();
              myChooseManualLogin = !dialog.isOK();
              mySelectedUser = dialog.getSelectedUser();
            }
          });
        }
        catch (InterruptedException ex) {
          LOG.error("");
          return null;
        }
        catch (InvocationTargetException ex) {
          LOG.error("");
          return null;
        }

        if (myChooseManualLogin) {
          return null;
        }
        userEmail = mySelectedUser;
        targetUser = getUserFromEmail(userEmail);
        if (targetUser != null && currentProject != null && Context.CURRENT_CONTEXT == null) {
          PropertiesComponent.getInstance(currentProject).setValue(GCP_USER, userEmail);
        }
      }

      if (targetUser != null) {
        try {
          return new AuthData(targetUser.getEmail(), targetUser.getGoogleLoginState().fetchAccessToken());
        }
        catch (IOException ex) {
          LOG.error("IOException creating authdata:" + ex.toString());
        }
      }

    }
    return null;
  }

  public static boolean isUrlGCP(@Nullable String url) {
    if (url != null) {
      return (StringUtil.startsWithIgnoreCase(url, GOOGLE_URL) ||
          StringUtil.startsWithIgnoreCase(url, GOOGLE_URL_ALT));
    }
    return false;
  }

  public static Context createContext(@Nullable String userName) {
    return new Context(userName);
  }

  @Nullable
  private static CredentialedUser getUserFromEmail(@Nullable String email) {
    if (Strings.isNullOrEmpty(email)) {
      return null;
    }

    for (CredentialedUser user : GoogleLogin.getInstance().getAllUsers().values()) {
      if (email != null && email.equalsIgnoreCase(user.getEmail())) {
        return user;
      }
    }

    return null;
  }

  @Override
  public void forgetPassword(@NotNull String url) {
    Project currentProject = getCurrentProject();

    if (currentProject != null) {
      PropertiesComponent.getInstance(currentProject).unsetValue(GCP_USER);
    }
  }

  @Nullable
  private static Project getCurrentProject() {
    Window activeWindow = WindowManagerEx.getInstanceEx().getMostRecentFocusedWindow();
    if (activeWindow == null) {
      return null;
    }
    return CommonDataKeys.PROJECT.getData(DataManager.getInstance().getDataContext(activeWindow));
  }

  /**
   * This class allows IJ to perform Git operations without a project, but with context that will give the authdataprovider
   * enough information to log in.  This is used in the checkout from GCP scenario, where the user has explicitly chosen
   * a GCP project (with username), but there isn't a project yet to choose from.
   */
  @SuppressWarnings("AssignmentToStaticFieldFromInstanceMethod")
  public static class Context {
    private static Context CURRENT_CONTEXT = null;
    private String myUserName;

    public Context(@Nullable String userName) {
      assert CURRENT_CONTEXT == null;
      CURRENT_CONTEXT = this;
      myUserName = userName;
    }

    public void Close() {
      if (CURRENT_CONTEXT == this) {
        CURRENT_CONTEXT = null;
      }
    }
  }
}
