/*
 * Copyright (C) 2015 The Android Open Source Project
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
package com.google.gct.idea.debugger;

import com.google.api.client.auth.oauth2.Credential;
import com.google.api.client.googleapis.auth.oauth2.GoogleCredential;
import com.google.api.client.googleapis.javanet.GoogleNetHttpTransport;
import com.google.api.client.http.HttpTransport;
import com.google.api.client.json.JsonFactory;
import com.google.api.client.json.jackson2.JacksonFactory;
import com.google.api.services.debugger.Debugger;
import com.google.api.services.debugger.model.Debuggee;
import com.google.api.services.debugger.model.ListDebuggeesResponse;
import com.google.common.base.Strings;
import com.google.gct.idea.elysium.ProjectSelector;
import com.google.gct.login.GoogleLogin;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.ui.ValidationInfo;
import com.intellij.ui.DocumentAdapter;
import org.jetbrains.annotations.Nullable;

import javax.swing.*;
import javax.swing.event.DocumentEvent;
import java.awt.*;
import java.io.File;
import java.io.IOException;
import java.security.GeneralSecurityException;
import java.util.Arrays;

/**
 * AppEngineUpdateDialog shows a dialog allowing the user to select a module and deploy.
 */
public class CloudAttachDialog extends DialogWrapper {
  private static final Logger LOG = Logger.getInstance(CloudAttachDialog.class);
  static final JsonFactory JSON_FACTORY = JacksonFactory.getDefaultInstance();

  private ProjectSelector myElysiumProjectId;
  private JPanel myPanel;
  private JComboBox myDebugeeTarget;

  public CloudAttachDialog(Project project) {
    super(project, true);

    init();
    initValidation();
    setTitle("Select a Debug Target");
    setOKButtonText("Attach");

    Window myWindow = getWindow();
    if (myWindow != null) {
      myWindow.setPreferredSize(new Dimension(310, 135));
    }

    myElysiumProjectId.getDocument().addDocumentListener(new DocumentAdapter() {
      @Override
      protected void textChanged(DocumentEvent e) {
        try {
          HttpTransport httpTransport = GoogleNetHttpTransport.newTrustedTransport();
          // TODO, show a list of debugees and allow the user to connect.

          myDebugeeTarget.removeAllItems();
          if (myElysiumProjectId.getProjectNumber() != null) {
            Credential credential = GoogleLogin.getInstance().getCredential();
            Debugger cloudDebuggerClient = new Debugger.Builder(httpTransport, JSON_FACTORY, credential)
              .setRootUrl("https://www-googleapis-staging.sandbox.google.com")
              .setApplicationName("Android Studio").build(); //"Android Studio"

            ListDebuggeesResponse debuggees =
              cloudDebuggerClient.debuggees().list().setProject(myElysiumProjectId.getProjectNumber().toString()).execute();
            if (debuggees != null &&  debuggees.getDebuggees() != null) {
              for (Debuggee debuggee : debuggees.getDebuggees()) {
                myDebugeeTarget.addItem(new DebugTarget(debuggee));
              }
            }
          }
        }
        catch (IOException ex) {
          Messages.showErrorDialog(ex.getMessage(), "Error querying debugee targets.");
        }
        catch (GeneralSecurityException ex) {
          Messages.showErrorDialog(ex.getMessage(), "Error querying debugee targets.");
        }
      }
    });
  }

  String mySavedProjectId;
  String mySavedDebugeeId;
  public String getProjectId() {
    return mySavedProjectId;
  }

  public String getDebugeeId() {
    return mySavedDebugeeId;
  }

   @Nullable
  @Override
  protected JComponent createCenterPanel() {
    return myPanel;
  }

  private void populateFields() {
    myElysiumProjectId.setText("");
  }

  @Override
  protected void doOKAction() {
    if (getOKAction().isEnabled()) {

      Long number = myElysiumProjectId.getProjectNumber();
      mySavedProjectId = number != null ? number.toString() : null;
      DebugTarget selectedItem = (DebugTarget)myDebugeeTarget.getSelectedItem();
      mySavedDebugeeId = selectedItem != null ? selectedItem.getId() : null;

      close(OK_EXIT_CODE);  // We close before kicking off the update so it doesn't interfere with the output window coming to focus.
    }
  }

  @Override
  protected ValidationInfo doValidate() {
    // These should not normally occur..
    if (!GoogleLogin.getInstance().isLoggedIn()) {
      return new ValidationInfo("You must be logged in to perform this action.");
    }

    if (Strings.isNullOrEmpty(myElysiumProjectId.getText())) {
      return new ValidationInfo("Please enter a Project ID.");
    }

    return null;
  }

  private void createUIComponents() {
  }

  static class DebugTarget {
    private Debuggee myDebugee;

    public DebugTarget(Debuggee debugee) {
      myDebugee = debugee;
    }

    public String getId() {
      return myDebugee.getId();
    }

    @Override
    public String toString() {
      return myDebugee.getDescription();
    }
  }
}
