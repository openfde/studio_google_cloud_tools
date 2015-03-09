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
import com.google.api.client.http.HttpTransport;
import com.google.api.client.json.JsonFactory;
import com.google.api.client.json.jackson2.JacksonFactory;
import com.google.api.client.repackaged.com.google.common.base.Strings;
import com.google.api.services.debugger.Debugger;
import com.google.api.services.debugger.model.*;
import com.google.gct.idea.util.GctBundle;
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
import com.intellij.util.containers.HashSet;
import com.intellij.util.xmlb.annotations.Transient;
import git4idea.GitUtil;
import git4idea.changes.GitChangeUtils;
import git4idea.repo.GitRepository;
import git4idea.repo.GitRepositoryManager;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.*;
import java.io.IOException;
import java.net.SocketTimeoutException;
import java.security.GeneralSecurityException;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * CloudDebugProcessState is serializable state that stores the current set of snapshots for a given GCP application.
 * It is used by a CloudDebugProcess, but its lifetime can span beyond a debug session and be used by the background process watcher.
 * This is the only class that has a {@link Debugger} client.  Therefore, it calls to update the breakpoint list during
 * polls and is called from the handler to perform the add and delete on the server side.
 */
public class CloudDebugProcessState implements RunProfileState {
  private static final Logger LOG = Logger.getInstance(CloudDebugProcessState.class);
  private static final JsonFactory JSON_FACTORY = JacksonFactory.getDefaultInstance();
  public static final String ROOT_URL = "https://www.googleapis.com";

  private String myEmailUser;
  private String myDebuggeeId;
  private String myProjectName;
  private String myProjectNumber;
  private String myWaitToken;

  private volatile List<Breakpoint> myCurrentServerBreakpointList = new ArrayList<Breakpoint>();
  private final ConcurrentHashMap<String, Breakpoint> myFullFinalBreakpoints = new ConcurrentHashMap<String, Breakpoint>();
  private Debugger myCloudDebuggerClient;
  private Project myProject;
  private String myStashMessage = null;
  private GitRepository mySourceRepository = null;
  private String myOriginalBranchName = null;
  private final Set<String> myLoadedFinalState = new HashSet<String>();

  /**
   * This constructor is used by deserialization of the stateserializer.
   * We use a separate serializer so we can ensure that the config is written to workspace.xml which is not shared
   * between users and is never checked in.
   */
  public CloudDebugProcessState() {
  }

  /**
   * CloudDebugProcessState can be initialized with partial state to indicate preferences on the runconfiguration.
   * When the process state is partial, the attach dialog is used to make it complete.
   * isValidDebuggee must be true for the attach to continue.
   * @param cloudDebuggerClient
   * @param emailUser
   * @param debuggeeId
   * @param projectName
   * @param projectNumber
   * @param project
   */
  public CloudDebugProcessState(@Nullable Debugger cloudDebuggerClient, @Nullable String emailUser, @Nullable String debuggeeId,
                                @Nullable String projectName, @Nullable String projectNumber, @Nullable Project project) {
    myCloudDebuggerClient = cloudDebuggerClient;
    myProject = project;
    setEmailUser(emailUser);
    setDebuggeeId(debuggeeId);
    setProjectName(projectName);
    setProjectNumber(projectNumber);
  }

  /**
   * This is a helper routine that converts a server {@link StatusMessage} to descriptive text.
   * @param statusMessage
   * @return
   */
  @Nullable
  public static String getErrorMessage(@Nullable StatusMessage statusMessage) {
    if (statusMessage== null || statusMessage.getIsError() != Boolean.TRUE) {
      return null;
    }
    String errorDescription = GctBundle.getString("clouddebug.fallbackerrormessage");
    if (statusMessage.getDescription() != null) {
      String formatString = statusMessage.getDescription().getFormat();
      Integer i = 0;
      // Parameters in the server version are encoded script style with '$'.
      String argString = "$" + i.toString();
      while(formatString.contains(argString)) {
        formatString = formatString.replace(argString, "%s");
        i++;
        argString = "$" + i.toString();
      }
      errorDescription = String.format(formatString, statusMessage.getDescription().getParameters());
    }
    if (!Strings.isNullOrEmpty(statusMessage.getRefersTo())) {
      errorDescription += " in " + statusMessage.getRefersTo();
    }
    return errorDescription;
  }

  /**
   * Returns a fully realized breakpoint with all results possibly asynchronously
   * @param id
   * @return
   */
  public void getTargetBreakpointAsync(@NotNull final String id, @NotNull final Ref<Breakpoint> resultingBreakpointRef,
                                       @NotNull final Runnable runnable) {
    List<Breakpoint> currentList = myCurrentServerBreakpointList;
    if (currentList == null) {
      LOG.warn("could not navigate to " + id + " because the current snapshot list is empty.");
      return;
    }

    resultingBreakpointRef.set(myFullFinalBreakpoints.get(id));
    if (!resultingBreakpointRef.isNull()) {
      runnable.run();
      return;
    }

    for (Breakpoint serverBreakpointCandidate : currentList) {
      if (serverBreakpointCandidate.getId().equals(id)) {
        resultingBreakpointRef.set(serverBreakpointCandidate);
        break;
      }
    }

    if (!resultingBreakpointRef.isNull()) {
      if (resultingBreakpointRef.get().getIsFinalState() != Boolean.TRUE) {
        runnable.run();
        return;
      }

      ApplicationManager.getApplication().executeOnPooledThread(new Runnable() {
        @Override
        public void run() {
          //At this point, the user has selected a final state breakpoint which is not yet hydrated.
          //So we query the server to get this final on a worker thread and then run the runnable back on ui
          GetBreakpointResponse response;
          try {
            response = myCloudDebuggerClient.debuggees().breakpoints()
              .get(getDebuggeeId(), id).execute();
            Breakpoint result = response.getBreakpoint();
            if (result != null) {
              resultingBreakpointRef.set(result);
              myFullFinalBreakpoints.put(id, result);
              SwingUtilities.invokeLater(runnable);
            }
          }
          catch (IOException e) {
            LOG.error("IOException hydrating a final snapshot ", e);
          }
        }
      });
      return;
    }
    LOG.warn("could not navigate to " + id + " because the id could not be found.");
  }

  /**
   * Errors on breakpoints (such as an unrecognized condition expression) come in asynchronously.
   * So we need to detect changes in the status message.
   * @param serverBreakpoint1
   * @param serverBreakpoint2
   * @return
   */
  @SuppressWarnings("ConstantConditions")
  private static boolean isStatusChanged(@NotNull Breakpoint serverBreakpoint1, @NotNull Breakpoint serverBreakpoint2) {
    if (serverBreakpoint1.getStatus() == null && serverBreakpoint2.getStatus() != null) {
      return true;
    }
    if (serverBreakpoint1.getStatus() != null && serverBreakpoint2.getStatus() == null) {
      return true;
    }
    if (serverBreakpoint1.getStatus() == null && serverBreakpoint2.getStatus() == null) {
      return false;
    }
    if (serverBreakpoint1.getStatus().getIsError() != serverBreakpoint2.getStatus().getIsError()) {
      return true;
    }
    if (serverBreakpoint1.getStatus().getIsError() == Boolean.TRUE
        && !Strings.isNullOrEmpty(serverBreakpoint1.getStatus().getDescription().getFormat())
        && !serverBreakpoint1.getStatus().getDescription().getFormat().equals(serverBreakpoint2.getStatus().getDescription().getFormat())) {
      return true;
    }
    return false;
  }

  /**
   * Called after deserialization, it initializes this state with the current project.
   * @param project
   */
  public void initialize(@NotNull Project project) {
    myProject = project;
    try {
      if (!Strings.isNullOrEmpty(getEmailUser()) && myCloudDebuggerClient == null) {
        CredentialedUser user = GoogleLogin.getInstance().getAllUsers().get(getEmailUser());
        Credential credential = null;
        if (user != null) {
          credential = user.getCredential();
        }
        if (credential != null) {
          HttpTransport httpTransport = GoogleNetHttpTransport.newTrustedTransport();
          myCloudDebuggerClient =
            new Debugger.Builder(httpTransport, JSON_FACTORY, credential).setRootUrl(ROOT_URL)
              .setApplicationName("Android Studio").build();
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
   * Returns the list of id's of snapshots that have entered final state.
   * This is called during serialization.
   * @return
   */
  @NotNull
  public List<String> getFinalIds() {
    final List<Breakpoint> currentList = getCurrentServerBreakpointList();
    List<String> result = new ArrayList<String>();
    for(Breakpoint serverBreakpoint : currentList) {
      if (serverBreakpoint != null && serverBreakpoint.getIsFinalState() == Boolean.TRUE) {
        result.add(serverBreakpoint.getId());
      }
    }
    return result;
  }

  /**
   * This is called during deserialization form the {@link CloudDebugProcessStateSerializer}
   * @param loadedFinalState
   */
  public void setFinalIds(@Nullable List<String> loadedFinalState) {
    if (loadedFinalState != null) {
      myLoadedFinalState.addAll(loadedFinalState);
    }
  }

  /**
   * Called from the {@link com.google.gct.idea.debugger.CloudBreakpointHandler} to remove breakpoints from the server.
   * @param breakpointId
   */
  void deleteBreakpoint(@NotNull String breakpointId) {
    if (myCloudDebuggerClient == null) {
      throw new AssertionError("Supplied credentials were null.");
    }
    try {
      myCloudDebuggerClient.debuggees().breakpoints().delete(getDebuggeeId(), breakpointId).execute();
    }
    catch(IOException ex) {
      LOG.error("exception deleting breakpoint " + breakpointId, ex);
    }
  }

  /**
   * Called during serialization to store the id in workspace.xml.
   * @return
   */
  @Nullable
  public String getDebuggeeId() {
    return myDebuggeeId;
  }

  /**
   * Called during deserialization from {@link com.google.gct.idea.debugger.CloudDebugProcessStateSerializer}
   * @param debuggeeId
   */
  protected void setDebuggeeId(@Nullable String debuggeeId) {
    myDebuggeeId = debuggeeId;
  }

  /**
   * Called from the CloudDebugProcessHandler to set a breakpoint.
   * @param serverBreakpoint
   * @param errorHandler
   * @return
   */
  String setBreakpoint(@NotNull Breakpoint serverBreakpoint, @Nullable BreakpointErrorHandler errorHandler) {
    if (myCloudDebuggerClient == null) {
      throw new AssertionError("Supplied credentials were null.");
    }
    try {
      SetBreakpointResponse addResponse = myCloudDebuggerClient.debuggees()
        .breakpoints().set(getDebuggeeId(), serverBreakpoint).execute();

      if (addResponse != null && addResponse.getBreakpoint() != null) {
        Breakpoint result = addResponse.getBreakpoint();
        if (result.getStatus() != null && result.getStatus().getIsError() == Boolean.TRUE && errorHandler != null &&
          result.getStatus().getDescription() != null) {
          errorHandler.handleError(getErrorMessage(result.getStatus()));
        }
        return addResponse.getBreakpoint().getId();
      }
    }
    catch(IOException ex) {
      LOG.error("exception setting a breakpoint", ex);
    }

    return null;
  }

  @Nullable
  @Override
  public ExecutionResult execute(Executor executor, @NotNull ProgramRunner runner) throws ExecutionException {
    return null;
  }

  /**
   * The stash message is how we identify which item to unstash when the session ends.
   * Stashes are ordered and may not necessarily have the same ordinal value because new stashes are inserted at the top.
   * @return
   */
  @Transient
  @Nullable
  public String getStashMessage() {
    return myStashMessage;
  }

  @Transient
  public void setStashMessage(@Nullable String stashMessage) {
    myStashMessage = stashMessage;
  }

  /**
   * The source repository is used during stash/unstash and sync to perform Git operations.
   * Right now we only support Git.  If we added citc or other clients, this would need to be factored out.
   * @return
   */
  @Transient
  @Nullable
  public GitRepository getSourceRepository() {
    return mySourceRepository;
  }

  @Transient
  public void setSourceRepository(@Nullable GitRepository sourceRepository) {
    mySourceRepository = sourceRepository;
  }

  /**
   * This is the branch the user was on before he started a debug session and we moved him to the target SHA.
   * @return
   */
  @Transient
  @Nullable
  public String getOriginalBranchName() {
    return myOriginalBranchName;
  }

  @Transient
  public void setOriginalBranchName(@Nullable String originalBranchName) {
    myOriginalBranchName = originalBranchName;
  }

  /**
   * The email user is stored in workspace.xml and is used during deserialization to recreated the debugger client.
   * @return
   */
  @Nullable
  protected String getEmailUser() {
    return myEmailUser;
  }

  protected void setEmailUser(@Nullable String emailUser) {
    myEmailUser = emailUser;
  }

  /**
   * The project number corresponds to the project name, but is not user friendly.  However its required in calls
   * to the debugger apiary.
   * @return
   */
  @Nullable
  protected String getProjectNumber() {
    return myProjectNumber;
  }

  protected void setProjectNumber(String projectNumber) {
    myProjectNumber = projectNumber;
  }

  /**
   * checkForChanges does a synchronous query to the server and compares the result to see if there are changes from the current state.
   * it returns true if a change is detected.
   * This is normally called from a background thread.
   * @return
   */
  @Transient
  public boolean checkForChanges(boolean blockingCall) {
    if (getDebuggeeId() == null || myCloudDebuggerClient == null) {
      return false;
    }

    if (!blockingCall) {
      myWaitToken = null;  //Reset the token so we don't wait.
    }

    List<Breakpoint> currentList;
    try {
      ListBreakpointsResponse response = myCloudDebuggerClient.debuggees().breakpoints()
        .list(getDebuggeeId()).setIncludeInactive(Boolean.TRUE).setAction("CAPTURE")
        .setStripResults(Boolean.TRUE).setWaitToken(myWaitToken).execute();
      currentList = response.getBreakpoints();
      myWaitToken = response.getWaitToken();
    }
    catch (SocketTimeoutException ex) {
      // Timeout is expected on a hanging get.
      return false;
    }
    catch (GoogleJsonResponseException ex) {
      // a 409 JsonResponseException also indicates a timeout.
      if ( ex.getDetails().getCode() == 409) {
        return false;
      }
      LOG.warn("exception listing breakpoints", ex);
      return false;
    }
    catch (IOException ex) {
      LOG.warn("exception listing breakpoints", ex);
      return false;
    }

    boolean changed = false;
    if (currentList != null) {
      Collections.sort(currentList, new Comparator<Breakpoint>() {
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
              if (s1.getLine().longValue() > s2.getLine().longValue()) {
                return 1;
              }
              if (s1.getLine().longValue() < s2.getLine().longValue()) {
                return -1;
              }
              return 0;
            }
            return s1.getPath().compareTo(s2.getPath());
          }
          if (o1.getFinalTime().getSeconds().longValue() == o2.getFinalTime().getSeconds().longValue()) {
            if (o1.getFinalTime().getNanos().intValue() == o2.getFinalTime().getNanos().intValue()) {
              return 0;
            }
            return o1.getFinalTime().getNanos() < o2.getFinalTime().getNanos() ? 1 : -1;
          }
          return o1.getFinalTime().getSeconds() < o2.getFinalTime().getSeconds() ? 1 : -1;
        }
      });

      if (myLoadedFinalState.size() > 0 && myCurrentServerBreakpointList.size() == 0) {
        int finalSize = 0;
        for(Breakpoint bp : currentList) {
          if (bp.getIsFinalState() == Boolean.TRUE) {
            finalSize++;
            if (!myLoadedFinalState.contains(bp.getId())) {
              changed = true;
              break;
            }
          }
        }

        changed |= finalSize != myLoadedFinalState.size();
      }
      else {
        changed = currentList.size() != myCurrentServerBreakpointList.size();
        if (!changed) {
          for (int i = 0; i < currentList.size(); i++) {
            changed = !currentList.get(i).getId().equals(myCurrentServerBreakpointList.get(i).getId()) ||
                      currentList.get(i).getIsFinalState() != myCurrentServerBreakpointList.get(i).getIsFinalState() ||
                      isStatusChanged(currentList.get(i), myCurrentServerBreakpointList.get(i));
            if (changed) break;
          }
        }
      }
    }
    else if (myCurrentServerBreakpointList.size() != 0) {
      changed = true;
    }

    if (changed) {
      //Clear out the obsolete breakpoint cache for old items.
      java.util.HashSet<String> toRemoveSet = new java.util.HashSet<String>();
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

    myCurrentServerBreakpointList = currentList != null ? currentList : new ArrayList<Breakpoint>();
    return changed;
  }

  /**
   * Used by serialization and de-serialization to store the project name
   * @return
   */
  public String getProjectName() {
    return myProjectName;
  }

  protected void setProjectName(String projectName) {
    myProjectName = projectName;
  }

  /**
   * Returns true if this state has a valid debug client that can poll for snapshot information.
   * @return
   */
  @Transient
  public boolean isValidDebuggee() {
    SyncResult result = checkSyncStashState();
    return result.isValidDebuggee();
  }

  /**
   * Returns true if the current source does not need to be sync'd or stashed.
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
        if (GitUtil.hasLocalChanges(true, myProject, targetLocalRepo.getRoot()) || GitUtil.hasLocalChanges(false, myProject,
                                                                                                           targetLocalRepo.getRoot())) {
          needsStash = true;
        }
        if (!com.google.common.base.Strings.isNullOrEmpty(targetLocalRepo.getCurrentRevision())
            && !com.google.common.base.Strings.isNullOrEmpty(cloudRepo.getRevisionId())
            && targetLocalRepo.getCurrentRevision() != null
            && !targetLocalRepo.getCurrentRevision().equals(cloudRepo.getRevisionId())) {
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

    public SyncResult(boolean invalidDebuggee, boolean needsStash, boolean needsSync, boolean isDeterminable,
                      @Nullable String targetSyncSHA, @Nullable GitRepository targetRepository) {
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
