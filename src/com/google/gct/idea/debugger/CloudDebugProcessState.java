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
import com.google.api.client.http.HttpTransport;
import com.google.api.client.json.JsonFactory;
import com.google.api.client.json.jackson2.JacksonFactory;
import com.google.api.client.repackaged.com.google.common.base.Strings;
import com.google.api.services.debugger.Debugger;
import com.google.api.services.debugger.model.*;
import com.google.gct.login.CredentialedUser;
import com.google.gct.login.GoogleLogin;
import com.intellij.execution.ExecutionException;
import com.intellij.execution.ExecutionResult;
import com.intellij.execution.Executor;
import com.intellij.execution.configurations.RunProfileState;
import com.intellij.execution.runners.ProgramRunner;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vcs.VcsException;
import com.intellij.util.containers.HashSet;
import com.intellij.util.xmlb.annotations.Transient;
import git4idea.GitUtil;
import git4idea.changes.GitChangeUtils;
import git4idea.repo.GitRepository;
import git4idea.repo.GitRepositoryManager;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.util.*;

/**
 * Created by benwu on 3/24/15.
 */
public class CloudDebugProcessState implements RunProfileState {
  private static final Logger LOG = Logger.getInstance(CloudDebugProcessState.class);
  private static final JsonFactory JSON_FACTORY = JacksonFactory.getDefaultInstance();

  private String myEmailUser;
  private String myDebugeeId;
  private String myProjectName;
  private String myProjectNumber;

  private volatile List<Breakpoint> myCurrentBreakpointList = new ArrayList<Breakpoint>();
  private Debugger myCloudDebuggerClient;
  private Project myProject;
  private String myStashMessage = null;
  private GitRepository mySourceRepository = null;
  private String myOriginalBranchName = null;
  private Set<String> myLoadedFinalState = new HashSet<String>();

  public CloudDebugProcessState() {
  }

  public CloudDebugProcessState(@Nullable Debugger cloudDebuggerClient, @Nullable String emailUser, @Nullable String debugeeId,
                                @Nullable String projectName, @Nullable String projectNumber, @Nullable Project project) {
    myCloudDebuggerClient = cloudDebuggerClient;
    myProject = project;
    setEmailUser(emailUser);
    setDebugeeId(debugeeId);
    setProjectName(projectName);
    setProjectNumber(projectNumber);
  }

  public void initialize(Project project) {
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
            new Debugger.Builder(httpTransport, JSON_FACTORY, credential).setRootUrl("https://www-googleapis-staging.sandbox.google.com")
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
  public List<Breakpoint> getCurrentBreakpointList() {
    return myCurrentBreakpointList;
  }

  public List<String> getFinalIds() {
    final List<Breakpoint> currentList = getCurrentBreakpointList();
    List<String> result = new ArrayList<String>();
    for(Breakpoint bp : currentList) {
      if (bp != null && bp.getIsFinalState() == Boolean.TRUE) {
        result.add(bp.getId());
      }
    }
    return result;
  }

  public void setFinalIds(List<String> loadedFinalState) {
    myLoadedFinalState.addAll(loadedFinalState);
  }

  void deleteBreakpoint(String breakpointId) {
    if (myCloudDebuggerClient == null) {
      throw new AssertionError("Supplied credentials were null.");
    }
    try {
      myCloudDebuggerClient.debuggees().breakpoints().delete(getDebugeeId(), breakpointId).execute();
    }
    catch(IOException ex) {
    }
  }

  public String getDebugeeId() {
    return myDebugeeId;
  }

  String setBreakpoint(Breakpoint breakpoint, @Nullable BreakpointErrorHandler errorHandler) {
    if (myCloudDebuggerClient == null) {
      throw new AssertionError("Supplied credentials were null.");
    }
    try {
      SetBreakpointResponse addResponse = myCloudDebuggerClient.debuggees()
        .breakpoints().set(getDebugeeId(), breakpoint).execute();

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
    }

    return null;
  }

  @Nullable
  public static String getErrorMessage(StatusMessage statusMessage) {
    if (statusMessage== null || statusMessage.getIsError() != Boolean.TRUE) {
      return null;
    }
    String errorDescription = "General error";
    if (statusMessage.getDescription() != null) {
      String formatString = statusMessage.getDescription().getFormat();
      Integer i = 0;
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

  @Nullable
  @Override
  public ExecutionResult execute(Executor executor, @NotNull ProgramRunner runner) throws ExecutionException {
    return null;
  }

  @Transient
  public String getStashMessage() {
    return myStashMessage;
  }

  @Transient
  public void setStashMessage(String stashMessage) {
    myStashMessage = stashMessage;
  }

  @Transient
  public GitRepository getSourceRepository() {
    return mySourceRepository;
  }

  @Transient
  public void setSourceRepository(GitRepository sourceRepository) {
    mySourceRepository = sourceRepository;
  }

  @Transient
  public String getOriginalBranchName() {
    return myOriginalBranchName;
  }

  @Transient
  public void setOriginalBranchName(String originalBranchName) {
    myOriginalBranchName = originalBranchName;
  }

  public String getEmailUser() {
    return myEmailUser;
  }

  public void setEmailUser(String emailUser) {
    myEmailUser = emailUser;
  }

  public void setDebugeeId(String debugeeId) {
    myDebugeeId = debugeeId;
  }

  public void setProjectName(String projectName) {
    myProjectName = projectName;
  }

  public String getProjectNumber() {
    return myProjectNumber;
  }

  public void setProjectNumber(String projectNumber) {
    myProjectNumber = projectNumber;
  }

  interface BreakpointErrorHandler {
    void handleError(String errorMessage);
  }

  @Transient
  public boolean checkForChanges() {
    if (getDebugeeId() == null || myCloudDebuggerClient == null) {
      return false;
    }

    List<Breakpoint> currentList = null;
    try {
      ListBreakpointsResponse response = myCloudDebuggerClient.debuggees().breakpoints().list(getDebugeeId()).setIncludeInactive(Boolean.TRUE).execute();
      currentList = response.getBreakpoints();
    }
    catch (IOException ex) {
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

      if (myLoadedFinalState.size() > 0 && myCurrentBreakpointList.size() == 0) {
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
        changed = currentList.size() != myCurrentBreakpointList.size();
        if (!changed) {
          for (int i = 0; i < currentList.size(); i++) {
            changed = !currentList.get(i).getId().equals(myCurrentBreakpointList.get(i).getId()) ||
                      currentList.get(i).getIsFinalState() != myCurrentBreakpointList.get(i).getIsFinalState() ||
                      isStatusChanged(currentList.get(i), myCurrentBreakpointList.get(i));
            if (changed) break;
          }
        }
      }
    }
    else if (myCurrentBreakpointList.size() != 0) {
      changed = true;
    }

    myCurrentBreakpointList = currentList != null ? currentList : new ArrayList<Breakpoint>();
    return changed;
  }

  private static boolean isStatusChanged(Breakpoint bp1, Breakpoint bp2) {
    if (bp1.getStatus() == null && bp2.getStatus() != null) {
      return true;
    }
    if (bp1.getStatus() != null && bp2.getStatus() == null) {
      return true;
    }
    if (bp1.getStatus() == null && bp2.getStatus() == null) {
      return false;
    }
    if (bp1.getStatus().getIsError() != bp2.getStatus().getIsError()) {
      return true;
    }
    if (bp1.getStatus().getIsError() == Boolean.TRUE
        && !Strings.isNullOrEmpty(bp1.getStatus().getDescription().getFormat())
        && !bp1.getStatus().getDescription().getFormat().equals(bp2.getStatus().getDescription().getFormat())) {
      return true;
    }
    return false;
  }

  public void deleteAll() {
    if (myCloudDebuggerClient == null) {
      throw new AssertionError("Supplied credentials were null.");
    }
    try {
      //first get the current set.
      ListBreakpointsResponse response = myCloudDebuggerClient.debuggees().breakpoints().list(getDebugeeId())
        .setIncludeInactive(Boolean.TRUE).execute();
      final List<Breakpoint> currentList = response.getBreakpoints();

      if (currentList != null) {
        for (Breakpoint bp : currentList) {
          myCloudDebuggerClient.debuggees()
            .breakpoints().delete(getDebugeeId(), bp.getId()).execute();
        }
      }
      myCurrentBreakpointList = null;
    }
    catch(IOException e) {
    }
  }

  public String getProjectName() {
    return myProjectName;
  }

  @Transient
  public Project getProject() {
    return myProject;
  }

  @Transient
  public boolean isValidDebuggee() {
    SyncResult result = checkSyncStashState();
    return result.isValidDebugee();
  }

  @Transient
  public boolean isValidSource() {
    SyncResult result = checkSyncStashState();
    return result.isValidSource();
  }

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
          if (getDebugeeId() != null && getDebugeeId().equals(debuggee.getId())) {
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
        if (GitUtil.hasLocalChanges(true, myProject, targetLocalRepo.getRoot()) || GitUtil.hasLocalChanges(false, myProject, targetLocalRepo.getRoot())) {
          needsStash = true;
        }
        if (!com.google.common.base.Strings.isNullOrEmpty(targetLocalRepo.getCurrentRevision()) &&
            !com.google.common.base.Strings.isNullOrEmpty(cloudRepo.getRevisionId()) &&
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

  public static class SyncResult {
    private boolean myInvalidDebuggee;
    private boolean myNeedsStash;
    private boolean myNeedsSync;
    private String myTargetSyncSHA;
    private GitRepository myTargetRepository;
    private boolean myIsDeterminable;

    public SyncResult(boolean invalidDebuggee, boolean needsStash, boolean needsSync, boolean isDeterminable,
                      String targetSyncSHA, GitRepository targetRepository) {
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

    public String getTargetSyncSHA() {
      return myTargetSyncSHA;
    }

    public boolean isValidDebugee() {
      return !myInvalidDebuggee;
    }

    public boolean isValidSource() {
      return !myInvalidDebuggee && !myNeedsStash && !myNeedsSync;
    }

    public GitRepository getTargetRepository() {
      return myTargetRepository;
    }

    public boolean isDeterminable() {
      return myIsDeterminable;
    }
  }
}
