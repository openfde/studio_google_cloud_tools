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
import com.google.api.client.googleapis.json.GoogleJsonResponseException;
import com.google.api.client.http.HttpRequest;
import com.google.api.client.http.HttpRequestInitializer;
import com.google.api.client.http.HttpTransport;
import com.google.api.client.json.JsonFactory;
import com.google.api.client.json.jackson2.JacksonFactory;
import com.google.api.client.repackaged.com.google.common.base.Strings;
import com.google.api.services.debugger.Debugger;
import com.google.api.services.debugger.model.*;
import com.google.common.util.concurrent.ListenableFuture;
import com.google.common.util.concurrent.SettableFuture;
import com.google.gct.login.CredentialedUser;
import com.google.gct.login.GoogleLogin;
import com.intellij.execution.ExecutionException;
import com.intellij.execution.ExecutionResult;
import com.intellij.execution.Executor;
import com.intellij.execution.configurations.RunProfileState;
import com.intellij.execution.runners.ProgramRunner;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Ref;
import com.intellij.openapi.vcs.VcsException;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.util.containers.HashSet;
import com.intellij.util.xmlb.annotations.Transient;
import git4idea.GitUtil;
import git4idea.changes.GitChangeUtils;
import git4idea.repo.GitRepository;
import git4idea.repo.GitRepositoryManager;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;

import javax.swing.*;
import java.io.IOException;
import java.net.SocketTimeoutException;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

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
  private static final int CONNECTION_TIMEOUT = 120 * 1000;

  private final ConcurrentHashMap<String, Breakpoint> myFullFinalBreakpoints = new ConcurrentHashMap<String, Breakpoint>();
  private final ProjectRepositoryState myProjectRepositoryState = new ProjectRepositoryState();
  private String myUserEmail;
  // DebuggeeId is defined by the cloud debugger service to represent a single target service that we can debug.
  private String myDebuggeeId;
  private String myProjectName;
  private String myProjectNumber;
  // A WaitToken is defined by the cloud debugger service to represent the entirety of the service state.
  // The state is defined by any combination of snapshots and their values.
  private String myWaitToken;
  private volatile List<Breakpoint> myCurrentServerBreakpointList = ContainerUtil.immutableList(new ArrayList<Breakpoint>());
  private Debugger myCloudDebuggerClient, myBlockingDebuggerClient;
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
    myBlockingDebuggerClient = client;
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

  private static Comparator<Breakpoint> getComparator() {
    return new Comparator<Breakpoint>() {
      private boolean isSourceLocationValid(SourceLocation sourceLocation) {
        if (sourceLocation == null) {
          return false;
        }
        if (Strings.isNullOrEmpty(sourceLocation.getPath())) {
          return false;
        }
        if (sourceLocation.getLine() == null) {
          return false;
        }
        return true;
      }

      @SuppressWarnings("ConstantConditions")
      @Override
      public int compare(Breakpoint o1, Breakpoint o2) {
        if (o2.getFinalTime() == null && o1.getFinalTime() != null) {
          return 1;
        }
        if (o2.getFinalTime() != null && o1.getFinalTime() == null) {
          return -1;
        }
        if (o2.getFinalTime() == null && o1.getFinalTime() == null) {
          //compare file and line
          SourceLocation s1 = o1.getLocation();
          SourceLocation s2 = o2.getLocation();
          boolean s1Valid = isSourceLocationValid(s1);
          boolean s2Valid = isSourceLocationValid(s2);
          if (!s1Valid && !s2Valid) {
            return 0;
          }
          if (s1Valid && !s2Valid) {
            return -1;
          }
          if (!s1Valid && s2Valid) {
            return 1;
          }
          if (s1.getPath().equals(s2.getPath())) {
            long s1Line = toLongValue(s1.getLine().longValue());
            long s2Line = toLongValue(s2.getLine().longValue());
            if (s1Line > s2Line) {
              return 1;
            }
            if (s1Line < s2Line) {
              return -1;
            }
            return 0;
          }
          return s1.getPath().compareTo(s2.getPath());
        }
        long s1Seconds = toLongValue(o1.getFinalTime().getSeconds());
        long s2Seconds = toLongValue(o2.getFinalTime().getSeconds());
        if (s1Seconds == s2Seconds) {
          int s1Nanos = toIntValue(o1.getFinalTime().getNanos());
          int s2Nanos = toIntValue(o2.getFinalTime().getNanos());
          if (s1Nanos == s2Nanos) {
            return 0;
          }
          return s1Nanos < s2Nanos ? 1 : -1;
        }
        return s1Seconds < s2Seconds ? 1 : -1;
      }
    };
  }

  static int toIntValue(Integer integer) {
    return integer != null ? integer.intValue() : 0;
  }

  static long toLongValue(Long longValue) {
    return longValue != null ? longValue.longValue() : 0;
  }

  /**
   * Returns a fully realized breakpoint with all results possibly asynchronously
   *
   * @param id
   * @return
   */
  @Nullable
  public ListenableFuture<Breakpoint> resolveBreakpointAsync(@NotNull final String id) {
    List<Breakpoint> currentList = myCurrentServerBreakpointList;
    if (currentList == null) {
      LOG.warn("could not navigate to " + id + " because the current snapshot list is empty.");
      return null;
    }

    final SettableFuture<Breakpoint> future = SettableFuture.create();
    final Ref<Breakpoint> resultingBreakpointRef = new Ref<Breakpoint>();
    if (!resultingBreakpointRef.isNull()) {
      future.set(resultingBreakpointRef.get());
      return future;
    }

    for (Breakpoint serverBreakpointCandidate : currentList) {
      if (serverBreakpointCandidate.getId().equals(id)) {
        resultingBreakpointRef.set(serverBreakpointCandidate);
        break;
      }
    }

    if (!resultingBreakpointRef.isNull()) {
      if (resultingBreakpointRef.get().getIsFinalState() != Boolean.TRUE) {
        future.set(resultingBreakpointRef.get());
        return future;
      }

      ApplicationManager.getApplication().executeOnPooledThread(new Runnable() {
        @Override
        public void run() {
          //At this point, the user has selected a final state breakpoint which is not yet hydrated.
          //So we query the server to get this final on a worker thread and then run the runnable back on ui
          GetBreakpointResponse response;
          try {
            //System.out.println("breakpoints().get(getDebuggeeId(), id).execute at " + System.currentTimeMillis());
            response = myCloudDebuggerClient.debuggees().breakpoints().get(getDebuggeeId(), id).execute();
            Breakpoint result = response.getBreakpoint();
            if (result != null) {
              resultingBreakpointRef.set(result);
              myFullFinalBreakpoints.put(id, result);
              SwingUtilities.invokeLater(new Runnable() {

                @Override
                public void run() {
                  future.set(resultingBreakpointRef.get());
                }
              });
            }
          }
          catch (IOException e) {
            LOG.error("IOException hydrating a final snapshot ", e);
            future.setException(e);
          }
        }
      });
      return future;
    }
    LOG.warn("could not resolve breakpoint " + id);

    return null;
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
              httpRequest.setConnectTimeout(CONNECTION_TIMEOUT);
              httpRequest.setReadTimeout(CONNECTION_TIMEOUT);
              credential.initialize(httpRequest);
            }
          };

          HttpTransport httpTransport = GoogleNetHttpTransport.newTrustedTransport();
          myCloudDebuggerClient =
            new Debugger.Builder(httpTransport, JSON_FACTORY, initializer).setRootUrl(ROOT_URL).setApplicationName("Android Studio")
              .build();
          myBlockingDebuggerClient =
            new Debugger.Builder(httpTransport, JSON_FACTORY, initializer).setRootUrl(ROOT_URL).setApplicationName("Android Studio")
              .build();
        }
      }
    }
    catch (IOException ex) {
      LOG.error("Error connecting to Cloud Debugger API", ex);
    }
    catch (GeneralSecurityException ex) {
      LOG.error("Error connecting to Cloud Debugger API", ex);
    }
  }

  @NotNull
  @Transient
  public List<Breakpoint> getCurrentServerBreakpointList() {
    return myCurrentServerBreakpointList;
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
      //System.out.println("debuggees().breakpoints().delete at " + System.currentTimeMillis());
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

      //System.out.println("debuggees().breakpoints().set at " + System.currentTimeMillis());
      SetBreakpointResponse addResponse = myCloudDebuggerClient.debuggees()
        .breakpoints().set(getDebuggeeId(), serverBreakpoint).execute();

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
   * checkForChanges does a synchronous query to the server and compares the result to see if there are changes from the current state.
   * it returns true if a change is detected.
   * This is normally called from a background thread.
   *
   * @return True if there are detected changes.
   */
  @Transient
  public boolean checkForChanges(boolean blockingCall) {
    return checkForChanges(blockingCall, true);
  }

  /**
   * checkForChanges does a synchronous query to the server and compares the result to see if there are changes from the current state.
   * it returns true if a change is detected.
   * This is normally called from a background thread.
   *
   * @return True if there are detected changes.
   */
  @Transient
  private boolean checkForChanges(boolean blockingCall, boolean retry) {
    if (getDebuggeeId() == null || myCloudDebuggerClient == null) {
      return false;
    }

    boolean changed;
    String tokenToSend = myWaitToken;
    if (!blockingCall) {
      tokenToSend = null;  //Reset the token so we don't wait.
    }

    List<Breakpoint> currentList;
    try {
      //System.out.println("debuggees().breakpoints().list at " + System.currentTimeMillis() + " with " + (tokenToSend != null ? tokenToSend : "null"));
      Debugger debugger = blockingCall ? myBlockingDebuggerClient : myCloudDebuggerClient;
      ListBreakpointsResponse response =
        debugger.debuggees().breakpoints().list(getDebuggeeId()).setIncludeInactive(Boolean.TRUE).setAction("CAPTURE")
          .setStripResults(Boolean.TRUE).setWaitToken(tokenToSend).execute();
      currentList = response.getBreakpoints();
      String responseWaitToken = response.getWaitToken();
      //System.out.println("response at " + System.currentTimeMillis() + " with " + responseWaitToken);
      if (blockingCall) {
        changed = true;
      }
      else {
        if (!Strings.isNullOrEmpty(responseWaitToken)) {
          changed = myWaitToken == null || !responseWaitToken.equals(myWaitToken);
        }
        else {
          changed = myWaitToken != null;
        }
      }
      myWaitToken = responseWaitToken;
    }
    catch (SocketTimeoutException ex) {
      //System.out.println("SocketTimeoutException");
      // Timeout is expected on a hanging get.
      return false;
    }
    catch (GoogleJsonResponseException ex) {
      // A 409 JsonResponseException is used by the server to indicate to us a change happened and
      // we need to requery.
      if (ex.getDetails().getCode() == 409) {
        if (retry) {
          //System.out.println("409 retry");
          return checkForChanges(blockingCall, false);
        }
        //System.out.println("409 ??");
        return false;
      }
      LOG.warn("exception listing breakpoints", ex);
      return false;
    }
    catch (IOException ex) {
      LOG.warn("exception listing breakpoints", ex);
      return false;
    }

    if (currentList != null) {
      Collections.sort(currentList, getComparator());
    }

    if (changed) {
      //Clear out the obsolete breakpoint cache for old items.
      HashSet<String> toRemoveSet = new HashSet<String>();
      toRemoveSet.addAll(myFullFinalBreakpoints.keySet());
      if (!toRemoveSet.isEmpty() && currentList != null) {
        for (Breakpoint bp : currentList) {
          toRemoveSet.remove(bp.getId());
        }
      }

      for (String idToRemove : toRemoveSet) {
        myFullFinalBreakpoints.remove(idToRemove);
      }
    }

    myCurrentServerBreakpointList =
      currentList != null ? ContainerUtil.immutableList(currentList) : ContainerUtil.immutableList(new ArrayList<Breakpoint>());
    return changed;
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
    SyncResult result = checkSyncStashState();
    return result.isValidDebuggee();
  }

  /**
   * Returns true if the current source does not need to be sync'd or stashed.
   *
   * @return
   */
  @Transient
  public boolean isValidSource() {
    SyncResult result = checkSyncStashState();
    return result.isValidSource();
  }

  /**
   * Checks the current source tree compares with the state described by the Cloud Debugger api.
   * Only Git is currently supported.
   *
   * @return
   */
  @NotNull
  @Transient
  public SyncResult checkSyncStashState() {
    GitRepositoryManager manager = GitUtil.getRepositoryManager(myProject);
    List<GitRepository> repositories = manager.getRepositories();
    CloudRepoSourceContext cloudRepo = null;

    boolean foundDebuggee = false;
    if (myCloudDebuggerClient != null && !com.google.common.base.Strings.isNullOrEmpty(getProjectNumber())) {
      ListDebuggeesResponse debuggees;
      try {
        debuggees = myCloudDebuggerClient.debuggees().list().setProject(getProjectNumber()).execute();
        for (Debuggee debuggee : debuggees.getDebuggees()) {
          if (getDebuggeeId() != null && getDebuggeeId().equals(debuggee.getId())) {
            foundDebuggee = true;
            List<SourceContext> contexts = debuggee.getSourceContexts();
            if (contexts != null) {
              for (SourceContext sourceContext : contexts) {
                cloudRepo = sourceContext.getCloudRepo();
                if (cloudRepo != null) {
                  break;
                }
              }
            }
          }
        }
      }
      catch (IOException ex) {
        LOG.error("Error detecting server side source context", ex);
      }
    }

    if (!foundDebuggee) {
      return new SyncResult(true, false, false, true, null, null);
    }

    GitRepository targetLocalRepo = null;
    if (cloudRepo != null) {
      for (GitRepository repository : repositories) {
        try {
          GitChangeUtils.resolveReference(myProject, repository.getRoot(), cloudRepo.getRevisionId());
          targetLocalRepo = repository;
          break;
        }
        catch (VcsException ex) {
          LOG.warn("cloud revision not found in local repo.  continuing search...");
        }
      }
    }

    boolean needsStash = false;
    boolean needsSync = false;
    String syncSHA = null;

    if (targetLocalRepo != null) {
      //check for local changes.
      try {
        if (GitUtil.hasLocalChanges(true, myProject, targetLocalRepo.getRoot()) ||
            GitUtil.hasLocalChanges(false, myProject, targetLocalRepo.getRoot())) {
          needsStash = true;
        }
        if (!com.google.common.base.Strings.isNullOrEmpty(targetLocalRepo.getCurrentRevision()) &&
            !com.google.common.base.Strings.isNullOrEmpty(cloudRepo.getRevisionId()) &&
            targetLocalRepo.getCurrentRevision() != null &&
            !targetLocalRepo.getCurrentRevision().equals(cloudRepo.getRevisionId())) {
          syncSHA = cloudRepo.getRevisionId();
          needsSync = true;
        }

      }
      catch (VcsException vcsException) {
        LOG.error("Error detecting local changes during attach", vcsException);
      }
    }

    return new SyncResult(false, needsStash, needsSync, targetLocalRepo != null, syncSHA, targetLocalRepo);
  }

  @NotNull
  public ProjectRepositoryState getProjectRepositoryState() {
    return myProjectRepositoryState;
  }

  interface BreakpointErrorHandler {
    void handleError(String errorMessage);
  }

  /**
   * The SyncResult fully describes the result from checking the current users' source with what the cloud debugger
   * is attached to on the server.
   */
  public static class SyncResult {
    private final boolean myInvalidDebuggee;
    private final boolean myNeedsStash;
    private final boolean myNeedsSync;
    private final String myTargetSyncSHA;
    private final GitRepository myTargetRepository;
    private final boolean myIsDeterminable;

    private SyncResult(boolean invalidDebuggee,
                       boolean needsStash,
                       boolean needsSync,
                       boolean isDeterminable,
                       @Nullable String targetSyncSHA,
                       @Nullable GitRepository targetRepository) {
      myInvalidDebuggee = invalidDebuggee;
      myNeedsStash = needsStash;
      myNeedsSync = needsSync;
      myIsDeterminable = isDeterminable;
      myTargetSyncSHA = targetSyncSHA;
      myTargetRepository = targetRepository;
    }

    public boolean needsStash() {
      return myNeedsStash;
    }

    public boolean needsSync() {
      return myNeedsSync;
    }

    @Nullable
    public String getTargetSyncSHA() {
      return myTargetSyncSHA;
    }

    public boolean isValidDebuggee() {
      return !myInvalidDebuggee;
    }

    public boolean isValidSource() {
      return !myInvalidDebuggee && !myNeedsStash && !myNeedsSync;
    }

    @Nullable
    public GitRepository getTargetRepository() {
      return myTargetRepository;
    }

    public boolean isDeterminable() {
      return myIsDeterminable;
    }
  }
}
