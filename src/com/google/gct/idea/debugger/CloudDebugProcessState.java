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
import com.google.api.client.googleapis.javanet.GoogleNetHttpTransport;
import com.google.api.client.http.HttpRequest;
import com.google.api.client.http.HttpRequestInitializer;
import com.google.api.client.http.HttpTransport;
import com.google.api.client.json.JsonFactory;
import com.google.api.client.json.jackson2.JacksonFactory;
import com.google.api.client.repackaged.com.google.common.base.Strings;
import com.google.api.services.debugger.Debugger;
import com.google.api.services.debugger.model.Breakpoint;
import com.google.api.services.debugger.model.SetBreakpointResponse;
import com.google.api.services.debugger.model.SourceLocation;
import com.google.common.collect.ImmutableList;
import com.google.gct.login.CredentialedUser;
import com.google.gct.login.GoogleLogin;
import com.intellij.execution.ExecutionException;
import com.intellij.execution.ExecutionResult;
import com.intellij.execution.Executor;
import com.intellij.execution.configurations.RunProfileState;
import com.intellij.execution.runners.ProgramRunner;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.project.Project;
import com.intellij.util.xmlb.annotations.Transient;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.util.List;

/**
 * CloudDebugProcessState is serializable state that stores the current set of snapshots for a given GCP application.
 * It is used by a CloudDebugProcess, but its lifetime can span beyond a debug session and be used by the background process watcher.
 * This is the only class that has a {@link Debugger} client.  Therefore, it calls to update the breakpoint list during
 * polls and is called from the handler to perform the add and delete on the server side.
 */
public class CloudDebugProcessState implements RunProfileState {
  public static final String ROOT_URL = "https://www.googleapis.com";
  private static final Logger LOG = Logger.getInstance(CloudDebugProcessState.class);
  private static final JsonFactory JSON_FACTORY = JacksonFactory.getDefaultInstance();
  private static final int CONNECTION_TIMEOUT_MS = 120 * 1000;

  private ProjectRepositoryState myProjectRepositoryState;
  private String myUserEmail;
  // DebuggeeId is defined by the cloud debugger service to represent a single target service that we can debug.
  private String myDebuggeeId;
  private String myProjectName;
  private String myProjectNumber;
  // A WaitToken is defined by the cloud debugger service to represent the entirety of the service state.
  // The state is defined by any combination of snapshots and their values.
  private String myWaitToken;
  private volatile List<Breakpoint> myCurrentServerBreakpointList = ImmutableList.of();
  private Debugger myCloudDebuggerClient;
  private Project myProject;

  /**
   * This constructor is used by deserialization of the stateserializer.
   * We use a separate serializer so we can ensure that the config is written to workspace.xml which is not shared
   * between users and is never checked in.
   */
  public CloudDebugProcessState() {
  }

  @TestOnly
  CloudDebugProcessState(Debugger client,
                         @Nullable String userEmail,
                         @Nullable String debuggeeId,
                         @Nullable String projectName,
                         @Nullable String projectNumber) {
    setUserEmail(userEmail);
    setDebuggeeId(debuggeeId);
    setProjectName(projectName);
    setProjectNumber(projectNumber);
    myCloudDebuggerClient = client;
  }

  /**
   * CloudDebugProcessState can be initialized with partial state to indicate preferences on the runconfiguration.
   * When the process state is partial, the attach dialog is used to make it complete.
   * isValidDebuggee must be true for the attach to continue.
   *
   * @param emailUser
   * @param debuggeeId
   * @param projectName
   * @param projectNumber
   * @param project
   */
  public CloudDebugProcessState(@Nullable String emailUser,
                                @Nullable String debuggeeId,
                                @Nullable String projectName,
                                @Nullable String projectNumber,
                                @Nullable Project project) {
    setUserEmail(emailUser);
    setDebuggeeId(debuggeeId);
    setProjectName(projectName);
    setProjectNumber(projectNumber);
    if (project != null) {
      initialize(project);
    }
  }

  /**
   * Called after deserialization, it initializes this state with the current project.
   *
   * @param project
   */
  public void initialize(@NotNull Project project) {
    myProject = project;
    try {
      if (!Strings.isNullOrEmpty(getUserEmail()) && myCloudDebuggerClient == null) {
        CredentialedUser user = GoogleLogin.getInstance().getAllUsers().get(getUserEmail());
        final Credential credential = (user != null ? user.getCredential() : null);
        if (credential != null) {
          HttpRequestInitializer initializer = new HttpRequestInitializer() {
            @Override
            public void initialize(HttpRequest httpRequest) throws IOException {
              httpRequest.setConnectTimeout(CONNECTION_TIMEOUT_MS);
              httpRequest.setReadTimeout(CONNECTION_TIMEOUT_MS);
              credential.initialize(httpRequest);
            }
          };

          HttpTransport httpTransport = GoogleNetHttpTransport.newTrustedTransport();
          myCloudDebuggerClient =
            new Debugger.Builder(httpTransport, JSON_FACTORY, initializer).setRootUrl(ROOT_URL).setApplicationName("Android Studio")
              .build();
        }
      }
    }
    catch (IOException ex) {
      LOG.warn("Error connecting to Cloud Debugger API", ex);
    }
    catch (GeneralSecurityException ex) {
      LOG.warn("Error connecting to Cloud Debugger API", ex);
    }
  }

  @Transient
  @Nullable
  public Debugger getCloudDebuggerClient() {
    return myCloudDebuggerClient;
  }

  @NotNull
  @Transient
  public List<Breakpoint> getCurrentServerBreakpointList() {
    return myCurrentServerBreakpointList;
  }

  public void setCurrentServerBreakpointList(List<Breakpoint> newBreakpointList) {
    myCurrentServerBreakpointList = newBreakpointList;
  }

  /**
   * Called from the {@link com.google.gct.idea.debugger.CloudBreakpointHandler} to remove breakpoints from the server.
   *
   * @param breakpointId
   */
  void deleteBreakpoint(@NotNull String breakpointId) {
    if (myCloudDebuggerClient == null) {
      throw new AssertionError("Supplied credentials were null.");
    }
    try {
      myCloudDebuggerClient.debuggees().breakpoints().delete(getDebuggeeId(), breakpointId).execute();
    }
    catch (IOException ex) {
      LOG.warn("exception deleting breakpoint " + breakpointId, ex);
    }
  }

  /**
   * Called during serialization to store the id in workspace.xml.
   *
   * @return
   */
  @Nullable
  public String getDebuggeeId() {
    return myDebuggeeId;
  }

  /**
   * Called during deserialization from {@link com.google.gct.idea.debugger.CloudDebugProcessStateSerializer}
   *
   * @param debuggeeId
   */
  public void setDebuggeeId(@Nullable String debuggeeId) {
    myDebuggeeId = debuggeeId;
  }

  /**
   * Called from the CloudDebugProcessHandler to set a breakpoint.
   *
   * @param serverBreakpoint
   * @param errorHandler
   * @return
   */
  String setBreakpoint(@NotNull Breakpoint serverBreakpoint, @Nullable BreakpointErrorHandler errorHandler) {
    if (myCloudDebuggerClient == null) {
      throw new AssertionError("Supplied credentials were null.");
    }
    try {

      // Delete old breakpoints at this location.
      List<Breakpoint> currentList = getCurrentServerBreakpointList();
      SourceLocation location = serverBreakpoint.getLocation();
      for (Breakpoint serverBp : currentList) {
        if (serverBp.getIsFinalState() != Boolean.TRUE &&
            serverBp.getLocation().getLine() != null &&
            serverBp.getLocation().getLine().equals(location.getLine()) &&
            !Strings.isNullOrEmpty(serverBp.getLocation().getPath()) &&
            serverBp.getLocation().getPath().equals(location.getPath())) {
          deleteBreakpoint(serverBp.getId());
        }
      }

      SetBreakpointResponse addResponse = myCloudDebuggerClient.debuggees().breakpoints().set(getDebuggeeId(), serverBreakpoint).execute();

      if (addResponse != null && addResponse.getBreakpoint() != null) {
        Breakpoint result = addResponse.getBreakpoint();
        if (result.getStatus() != null && result.getStatus().getIsError() == Boolean.TRUE && errorHandler != null &&
            result.getStatus().getDescription() != null) {
          errorHandler.handleError(BreakpointUtil.getUserErrorMessage(result.getStatus()));
        }
        return addResponse.getBreakpoint().getId();
      }
    }
    catch (IOException ex) {
      LOG.error("exception setting a breakpoint", ex);
    }

    return null;
  }

  @Nullable
  @Override
  public ExecutionResult execute(Executor executor, @NotNull ProgramRunner runner) throws ExecutionException {
    // There is nothing to execute.  We set up all of our state in CloudDebugRunner.
    return null;
  }

  /**
   * The email user is stored in workspace.xml and is used during deserialization to recreate the debugger client.
   *
   * @return
   */
  @Nullable
  public String getUserEmail() {
    return myUserEmail;
  }

  public void setUserEmail(@Nullable String userEmail) {
    myUserEmail = userEmail;
  }


  /**
   * @return The waitToken for use during serialization.
   */
  @Nullable
  public String getWaitToken() {
    return myWaitToken;
  }

  /**
   * Sets the wait token (called during serialization).
   *
   * @param waitToken
   */
  public void setWaitToken(@Nullable String waitToken) {
    myWaitToken = waitToken;
  }

  /**
   * The project number corresponds to the project name, but is not user friendly.  However its required in calls
   * to the debugger apiary.
   *
   * @return
   */
  @Nullable
  public String getProjectNumber() {
    return myProjectNumber;
  }

  public void setProjectNumber(String projectNumber) {
    myProjectNumber = projectNumber;
  }

  /**
   * Used by serialization and de-serialization to store the project name
   *
   * @return
   */
  public String getProjectName() {
    return myProjectName;
  }

  public void setProjectName(String projectName) {
    myProjectName = projectName;
  }

  /**
   * Returns true if this state has a valid debug client that can poll for snapshot information.
   *
   * @return
   */
  @Transient
  public boolean isValidDebuggee() {
    ProjectRepositoryState.SyncResult result = getProjectRepositoryState().checkSyncStashState();
    return result.isValidDebuggee();
  }

  /**
   * Returns true if the current source does not need to be sync'd or stashed.
   *
   * @return
   */
  @Transient
  public boolean isValidSource() {
    ProjectRepositoryState.SyncResult result = getProjectRepositoryState().checkSyncStashState();
    return result.isValidSource();
  }

  @Transient
  @NotNull
  public ProjectRepositoryState getProjectRepositoryState() {
    if (myProjectRepositoryState == null) {
      myProjectRepositoryState = new ProjectRepositoryState(this);
    }
    return myProjectRepositoryState;
  }

  @Transient
  public Project getProject() {
    return myProject;
  }

  interface BreakpointErrorHandler {
    void handleError(String errorMessage);
  }
}
