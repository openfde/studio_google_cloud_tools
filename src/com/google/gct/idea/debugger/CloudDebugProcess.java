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

import com.google.api.client.repackaged.com.google.common.base.Strings;
import com.google.api.client.util.Maps;
import com.google.api.services.debugger.model.Breakpoint;
import com.google.gct.idea.debugger.ui.CloudDebugHistoricalSnapshots;
import com.google.gct.idea.util.GctBundle;
import com.intellij.debugger.ui.DebuggerContentInfo;
import com.intellij.debugger.ui.breakpoints.BreakpointManager;
import com.intellij.dvcs.DvcsUtil;
import com.intellij.execution.configurations.GeneralCommandLine;
import com.intellij.execution.configurations.RunProfile;
import com.intellij.execution.process.ProcessHandler;
import com.intellij.execution.ui.RunnerLayoutUi;
import com.intellij.execution.ui.layout.LayoutAttractionPolicy;
import com.intellij.execution.ui.layout.LayoutViewOptions;
import com.intellij.execution.ui.layout.PlaceInGrid;
import com.intellij.openapi.actionSystem.*;
import com.intellij.openapi.application.AccessToken;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.components.ServiceManager;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.progress.Task;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.ContentIterator;
import com.intellij.openapi.roots.ProjectFileIndex;
import com.intellij.openapi.ui.ComponentWithActions;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.util.Computable;
import com.intellij.openapi.util.Key;
import com.intellij.openapi.util.Ref;
import com.intellij.openapi.vcs.VcsException;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VfsUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiJavaFile;
import com.intellij.psi.PsiManager;
import com.intellij.ui.content.Content;
import com.intellij.util.Consumer;
import com.intellij.xdebugger.XDebugProcess;
import com.intellij.xdebugger.XDebugSession;
import com.intellij.xdebugger.XDebuggerManager;
import com.intellij.xdebugger.XSourcePosition;
import com.intellij.xdebugger.breakpoints.XBreakpoint;
import com.intellij.xdebugger.breakpoints.XBreakpointHandler;
import com.intellij.xdebugger.breakpoints.XBreakpointManager;
import com.intellij.xdebugger.evaluation.XDebuggerEditorsProvider;
import com.intellij.xdebugger.frame.XExecutionStack;
import com.intellij.xdebugger.frame.XSuspendContext;
import com.intellij.xdebugger.ui.XDebugTabLayouter;
import git4idea.GitPlatformFacade;
import git4idea.GitVcs;
import git4idea.branch.GitBrancher;
import git4idea.commands.*;
import git4idea.config.GitVersionSpecialty;
import git4idea.i18n.GitBundle;
import git4idea.stash.GitStashUtils;
import git4idea.ui.StashInfo;
import git4idea.util.GitUIUtil;
import git4idea.util.LocalChangesWouldBeOverwrittenHelper;
import git4idea.util.UntrackedFilesNotifier;
import icons.GoogleCloudToolsIcons;
import org.jetbrains.annotations.NonNls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.java.debugger.JavaDebuggerEditorsProvider;

import javax.swing.*;
import java.text.DateFormat;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.Timer;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

import static git4idea.commands.GitLocalChangesWouldBeOverwrittenDetector.Operation.MERGE;

/**
 * CloudDebugProcess is the controller that represents our attached state to the server.
 * It provides the breakpoint handler as well as functionality for stepover/into (which is disabled)
 * Most importantly for the Cloud Debugger, it customizes the UI layout and polls the server for changes.
 * It also sets the debug session to a certain snapshot when appropriate which requires the creation
 * of a {@link CloudExecutionStack}.
 * CloudDebugProcess only exists for the duration of the IDE debug session.
 * It also contains within it state {@link CloudDebugProcessState} which can live beyond the lifetime
 * of the debug session and be serialized into workspace.xml state.
 */
public class CloudDebugProcess extends XDebugProcess {
  private static final Map<Project, Map<String, VirtualFile>> ourLocationMaps = new ConcurrentHashMap<Project, Map<String, VirtualFile>>();
  private static final int ourInitialDelay = 2000;
  private static final int ourPeriod = 500;
  private final List<CloudBreakListChanged> myBreakpointListChangedListeners = new ArrayList<CloudBreakListChanged>();
  private final XBreakpointHandler<?>[] myXBreakpointHandlers = new XBreakpointHandler<?>[]{
    new CloudBreakpointHandler(this),
  };
  private CloudDebugProcessState myProcessState;
  private Timer myListBreakpointsJob = null;
  private volatile Breakpoint myCurrentSnapshot = null;

  CloudDebugProcess(@NotNull XDebugSession session) {
    super(session);
  }

  /**
   * Creates a map from package-path syntax to VirtualFile which allows us to build IDE sourcelocations given
   * information from the Cloud Debugger api.
   * We only do a force refresh when re-attaching to a target because the project state may change between debug sessions.
   * @param project
   * @param forceRefresh
   */
  public static void initializeLocations(@NotNull final Project project, boolean forceRefresh) {
    if (forceRefresh || !ourLocationMaps.containsKey(project)) {
      final Map<String, VirtualFile> locationMap = Maps.newHashMap(); // The inner does not have to be concurrent.
      ProjectFileIndex.SERVICE.getInstance(project).iterateContent(new ContentIterator() {
        @Override
        public boolean processFile(VirtualFile fileOrDir) {
          String cloudPathIndex = getCloudPathFromFile(project, fileOrDir);
          if (!Strings.isNullOrEmpty(cloudPathIndex)) {
            locationMap.put(cloudPathIndex, fileOrDir);
          }
          return true;
        }
      });
      ourLocationMaps.put(project, locationMap);
    }
  }

  /**
   * Given the cloud path in package form (com/google/gct/idea/debugger/CloudDebugProcess.java) it returns
   * the VirtualFile within the IDE that represents that class.
   * @param project
   * @param cloudPath
   * @return
   */
  public static VirtualFile getFileFromCloudPath(@NotNull Project project, @NotNull String cloudPath) {
    return ourLocationMaps.get(project).get(cloudPath);
  }

  /**
   * Given a VirtualFile, returns the package path format for it.
   * @param project
   * @param file
   * @return
   */
  private static String getCloudPathFromFile(@Nullable Project project, @Nullable VirtualFile file) {
    if (file == null || project == null) {
      return null;
    }
    PsiFile javaFile = PsiManager.getInstance(project).findFile(file);
    if (!(javaFile instanceof  PsiJavaFile)) {
      return null;
    }
    return getCloudPathFromJavaFile((PsiJavaFile)javaFile);
  }

  public static String getCloudPathFromJavaFile(PsiJavaFile javaFile) {
    return javaFile.getPackageName().replace('.', '/') + "/" + javaFile.getName();
  }

  /**
   * The value returned from the method is immutable and is safe to access on multiple threads.
   * However, multiple successive calls to this method may return a different list.
   * Therefore, callers must store the return value locally to operate on it and should not call
   * this method repeatedly expecting the same list.
   * @return
   */
  public List<Breakpoint> getCurrentBreakpointList() {
    return getProcessState().getCurrentServerBreakpointList();
  }

  /**
   * Returns the breakpoint (snapshot) that the debug session is currently analyzing.
   * @return
   */
  public Breakpoint getCurrentSnapshot() {
    return myCurrentSnapshot;
  }

  /**
   * Finds the snapshot associated with the given id and sets it as the active snapshot in the current debug session.
   * @param id
   */
  public void navigateToSnapshot(@NotNull String id) {
    final Ref<Breakpoint> targetserverBreakpointRef = new Ref<Breakpoint>();

    myProcessState.getTargetBreakpointAsync(id, targetserverBreakpointRef, new Runnable() {
                                              @Override
                                              public void run() {
                                                Breakpoint result = targetserverBreakpointRef.get();

                                                if (result.getIsFinalState() != Boolean.TRUE ||
                                                    result.getStackFrames() == null) {
                                                  getBreakpointHandler().navigateTo(result);
                                                  return;
                                                }

                                                if (myCurrentSnapshot == null ||
                                                     !myCurrentSnapshot.getId().equals(result.getId())) {
                                                  Date brokenTime = new Date(result.getFinalTime().getSeconds() * 1000);
                                                  DateFormat df = new SimpleDateFormat("hh:mm:ss zzz  (dd MMM yyyy)");
                                                  myCurrentSnapshot = result;
                                                  if (!getXDebugSession().isStopped()) {
                                                    getXDebugSession().positionReached(new MySuspendContext(
                                                      new CloudExecutionStack(getXDebugSession().getProject(),
                                                                              GctBundle.getString("clouddebug.stackat", df.format(brokenTime)),
                                                                              result.getStackFrames(), result.getVariableTable(),
                                                                              result.getEvaluatedExpressions())));
                                                  }
                                                }
                                              }
                                            }
    );
  }

  /**
   * Initializes the current state, synchronously checks for the latest set of changes and kicks off the background
   * job to poll for changes.
   * @param processState
   */
  public void initialize(@NotNull CloudDebugProcessState processState) {
    myProcessState = processState;
    myCurrentSnapshot = null;

    new Task.Modal(getXDebugSession().getProject(), GctBundle.getString("clouddebug.attachingtext"), false) {
      @Override
      public void run(@NotNull ProgressIndicator indicator) {
        indicator.setIndeterminate(true);
        myProcessState.checkForChanges(false);

        if (myProcessState.getSourceRepository() != null) {
          List<VirtualFile> list = VfsUtil.markDirty(true, true, myProcessState.getSourceRepository().getRoot());
          if (!list.isEmpty()) {
            LocalFileSystem.getInstance().refreshFiles(list, false, true, null);
          }
        }
      }
    }.queue();

    initializeLocations(getXDebugSession().getProject(), true);
    // Start breakpoints refresh job on first use.
    if (myListBreakpointsJob == null) {
      myListBreakpointsJob = new Timer("list breakpoints");
      final Runnable runnable = new Runnable() {
        @Override
        public void run() {
          if (myProcessState.checkForChanges(true)) {
            onBreakpointListChanged();
          }
          Timer timer = myListBreakpointsJob;
          if (timer != null) {
            try {
              // We run after a short period to act as a throttle.
              timer.schedule(new RunnableTimerTask(this), ourPeriod);
            }
            catch(IllegalStateException ex) {
              //This can happen in rare race conditions and isnt an error.  We just ignore it.
            }
          }
        }
      };

      myListBreakpointsJob.schedule(new RunnableTimerTask(runnable), ourInitialDelay);
      SwingUtilities.invokeLater(new Runnable() {
        @Override
        public void run() {
          getBreakpointHandler().createIDERepresentationsIfNecessary(getCurrentBreakpointList());
        }
      });
    }
  }

  static class RunnableTimerTask extends TimerTask {
    private final Runnable myRunnable;
    public RunnableTimerTask(@NotNull Runnable runnable) {
      myRunnable = runnable;
    }
    @Override
    public void run() {
      myRunnable.run();
    }
  }

  public void addListener(@NotNull CloudBreakListChanged listener) {
    myBreakpointListChangedListeners.add(listener);
  }

  public void removeListener(@NotNull CloudBreakListChanged listener) {
    myBreakpointListChangedListeners.remove(listener);
  }

  @NotNull
  @Override
  public XBreakpointHandler<?>[] getBreakpointHandlers() {
    return myXBreakpointHandlers;
  }

  @NotNull
  public CloudBreakpointHandler getBreakpointHandler() {
    return (CloudBreakpointHandler)myXBreakpointHandlers[0];
  }

  @NotNull
  @Override
  public XDebuggerEditorsProvider getEditorsProvider() {
    return new JavaDebuggerEditorsProvider();
  }

  @Nullable
  @Override
  protected ProcessHandler doGetProcessHandler() {
    return new CloudDebugProcessHandler(this);
  }

  @Override
  public boolean checkCanPerformCommands() {
    Messages.showErrorDialog("The Cloud Debugger does not pause execution.  Therefore, this feature is unavailable.", "Not Supported");
    return false;
  }

  @Override
  public void startStepOver() {
  }

  @Override
  public void startStepInto() {
  }

  @Override
  public void startStepOut() {
  }

  @Override
  public void resume() {
  }

  @Override
  public void runToPosition(@NotNull XSourcePosition position) {
  }

  @Override
  public void stop() {
    if (myListBreakpointsJob != null) {
      myListBreakpointsJob.cancel();
    }
    myListBreakpointsJob = null;

    RunProfile profile = getXDebugSession().getRunProfile();
    if (profile instanceof CloudDebugRunConfiguration) {
      ((CloudDebugRunConfiguration)profile).setProcessState(myProcessState);
    }

    if (myProcessState.getSourceRepository() != null) {
      final VirtualFile root = myProcessState.getSourceRepository().getRoot();

      //check for an unstash requirement.
      final Ref<StashInfo> targetStash = new Ref<StashInfo>();
      if (!Strings.isNullOrEmpty(myProcessState.getStashMessage())) {
        GitStashUtils.loadStashStack(getXDebugSession().getProject(), root, new Consumer<StashInfo>() {
          @Override
          public void consume(StashInfo stashInfo) {
            if (!Strings.isNullOrEmpty(stashInfo.getMessage()) && stashInfo.getMessage().equals(myProcessState.getStashMessage())) {
              targetStash.set(stashInfo);
            }
          }
        });
      }

      // If an unstash is required, we will always have an original branch name as well.
      if (!Strings.isNullOrEmpty(myProcessState.getOriginalBranchName())) {
        assert myProcessState.getOriginalBranchName() != null;
        String branchDisplayName = myProcessState.getOriginalBranchName();
        if (branchDisplayName.length() > 10) {
          branchDisplayName = branchDisplayName.substring(0, 7) + "...";
        }
        if (Messages.showYesNoDialog(GctBundle.getString("clouddebug.restorestash", branchDisplayName),
                                     GctBundle.getString("clouddebug.restorechanges.title"),
                                     Messages.getInformationIcon()) == Messages.YES) {
          final GitBrancher brancher = ServiceManager.getService(getXDebugSession().getProject(), GitBrancher.class);
          brancher.checkout(myProcessState.getOriginalBranchName(), Collections.singletonList(myProcessState.getSourceRepository()),
                            new Runnable() {
                              @Override
                              public void run() {
                                myProcessState.getSourceRepository().update();
                                if (!targetStash.isNull()) {
                                  unstash(targetStash, root);
                                }
                              }
                            });
        }
      }
    }

    XBreakpointManager breakpointManager = XDebuggerManager.getInstance(getXDebugSession().getProject()).getBreakpointManager();
    for (XBreakpoint bp : breakpointManager.getAllBreakpoints()) {
      com.intellij.debugger.ui.breakpoints.Breakpoint cloudBreakpoint = BreakpointManager.getJavaBreakpoint(bp);
      if (!(cloudBreakpoint instanceof CloudLineBreakpointType.CloudLineBreakpoint)) {
        continue;
      }
      CloudLineBreakpointType.CloudLineBreakpoint cloudLineBreakpoint = (CloudLineBreakpointType.CloudLineBreakpoint)cloudBreakpoint;
      cloudLineBreakpoint.setVerified(false);
      cloudLineBreakpoint.setErrorMessage(null);
      cloudLineBreakpoint.updateUI();
    }
  }

  public XDebugSession getXDebugSession() {
    return getSession();
  }

  private void unstash(@NotNull final Ref<StashInfo> targetStash, @NotNull final VirtualFile root) {
    if (myProcessState.getSourceRepository() == null
      || myProcessState.getOriginalBranchName() == null
      || (!myProcessState.getOriginalBranchName().equals(myProcessState.getSourceRepository().getCurrentBranchName())
       && !myProcessState.getOriginalBranchName().equals(myProcessState.getSourceRepository().getCurrentRevision()))) {
      Messages.showErrorDialog(GctBundle.getString("clouddebug.erroroncheckout", myProcessState.getOriginalBranchName()), "Error");
      return;
    }
    final GitLineHandler h = new GitLineHandler(getXDebugSession().getProject(), root, GitCommand.STASH);
    h.addParameters("apply");
    h.addParameters("--index");
    addStashParameter(h, targetStash.get().getStash());
    final AtomicBoolean conflict = new AtomicBoolean();

    h.addLineListener(new GitLineHandlerAdapter() {
      @Override
      public void onLineAvailable(String line, Key outputType) {
        if (line.contains("Merge conflict")) {
          conflict.set(true);
        }
      }
    });
    GitUntrackedFilesOverwrittenByOperationDetector untrackedFilesDetector = new GitUntrackedFilesOverwrittenByOperationDetector(root);
    GitLocalChangesWouldBeOverwrittenDetector localChangesDetector = new GitLocalChangesWouldBeOverwrittenDetector(root, MERGE);
    h.addLineListener(untrackedFilesDetector);
    h.addLineListener(localChangesDetector);

    AccessToken token = DvcsUtil.workingTreeChangeStarted(getXDebugSession().getProject());
    try {
      final Ref<GitCommandResult> result = Ref.create();
      ProgressManager.getInstance().run(new Task.Modal(h.project(), GitBundle.getString("unstash.unstashing"), false) {
        @Override
        public void run(@NotNull final ProgressIndicator indicator) {
          indicator.setIndeterminate(true);
          h.addLineListener(new GitHandlerUtil.GitLineHandlerListenerProgress(indicator, h, "stash", false));
          Git git = ServiceManager.getService(Git.class);
          result.set(git.runCommand(new Computable.PredefinedValueComputable<GitLineHandler>(h)));
        }
      });

      ServiceManager.getService(getXDebugSession().getProject(), GitPlatformFacade.class).hardRefresh(root);
      GitCommandResult res = result.get();
      if (conflict.get()) {
        Messages.showDialog(GctBundle.getString("clouddebug.unstashmergeconflicts"), "Merge Conflicts", new String[]{"Ok"}, 0,
                            Messages.getErrorIcon());

      }
      else if (untrackedFilesDetector.wasMessageDetected()) {
        UntrackedFilesNotifier
          .notifyUntrackedFilesOverwrittenBy(getXDebugSession().getProject(), root, untrackedFilesDetector.getRelativeFilePaths(), "unstash", null);
      }
      else if (localChangesDetector.wasMessageDetected()) {
        LocalChangesWouldBeOverwrittenHelper
          .showErrorDialog(getXDebugSession().getProject(), root, "unstash", localChangesDetector.getRelativeFilePaths());
      }
      else if (!res.success()) {
        GitUIUtil.showOperationErrors(getXDebugSession().getProject(), h.errors(), h.printableCommandLine());
      }
      else if (res.success()) {
        ProgressManager.getInstance()
          .run(new Task.Modal(getXDebugSession().getProject(),
                              GctBundle.getString("clouddebug.removestashx", targetStash.get().getStash()), false) {
            @Override
            public void run(@NotNull ProgressIndicator indicator) {
              if (myProject == null) {
                return;
              }
              final GitSimpleHandler h = new GitSimpleHandler(myProject, root, GitCommand.STASH);
              h.addParameters("drop");
              addStashParameter(h, targetStash.get().getStash());
              try {
                h.run();
                h.unsilence();
              }
              catch (final VcsException ex) {
                ApplicationManager.getApplication().invokeLater(new Runnable() {
                  @Override
                  public void run() {
                    GitUIUtil.showOperationError(myProject, ex, h.printableCommandLine());
                  }
                });
              }
            }
          });

      }
    }
    finally {
      DvcsUtil.workingTreeChangeFinished(getXDebugSession().getProject(), token);
    }
  }

  /**
   * Called when the poll job detects a change in the list of breakpoints.
   * It will disable the ide breakpoint and move the debug session to that snapshot if nothing has
   * yet been selected.
   */
  void onBreakpointListChanged() {
    // We always snap the current breakpoint list before working on it.
    final List<Breakpoint> currentList = getCurrentBreakpointList();
    if (currentList != null) {
      SwingUtilities.invokeLater(new Runnable() {
        @Override
        public void run() {
          getBreakpointHandler().createIDERepresentationsIfNecessary(currentList);
        }
      });
      for (Breakpoint bp : currentList) {
        final XBreakpoint breakpointHit = getBreakpointHandler().getEnabledXBreakpoint(bp);
        if (breakpointHit == null) {
          continue;
        }

        if (bp.getIsFinalState() == Boolean.TRUE && (bp.getStatus() == null || bp.getStatus().getIsError() != Boolean.TRUE)) {
          //if we have a final state breakpoint, we disable the ide breakpoint
          // and if the user hasn't selected a snapshot, we navigate to the first snapshot received during the session.
          if (myCurrentSnapshot == null) {
            final Ref<Breakpoint> resolvedBreakpoint = new Ref<Breakpoint>();
            myProcessState.getTargetBreakpointAsync(bp.getId(), resolvedBreakpoint, new Runnable() {
              @Override
              public void run() {
                //time to break!
                Breakpoint result = resolvedBreakpoint.get();
                Date brokenTime = new Date(result.getFinalTime().getSeconds() * 1000);
                DateFormat df = new SimpleDateFormat("hh:mm:ss zzz  (dd MMM yyyy)");
                myCurrentSnapshot = result;

                if (!getXDebugSession().isStopped()) {
                  getXDebugSession().positionReached(new MySuspendContext(
                    new CloudExecutionStack(getXDebugSession().getProject(), "Stack at " + df.format(brokenTime),
                                            result.getStackFrames(),
                                            result.getVariableTable(),
                                            result.getEvaluatedExpressions())));
                }
              }
            });
          }
          if (!getXDebugSession().isStopped()) {
            getBreakpointHandler().setStateToDisabled(bp);
          }
        }
        else if (bp.getIsFinalState() == Boolean.TRUE) {
          // then this is an error state breakpoint.
          com.intellij.debugger.ui.breakpoints.Breakpoint cloudBreakpoint = BreakpointManager.getJavaBreakpoint(breakpointHit);
          if (bp.getStatus() != null && bp.getStatus().getIsError() == Boolean.TRUE &&
               cloudBreakpoint instanceof CloudLineBreakpointType.CloudLineBreakpoint) {
            ((CloudLineBreakpointType.CloudLineBreakpoint)cloudBreakpoint).setErrorMessage(
              CloudDebugProcessState.getErrorMessage(bp.getStatus()));
            cloudBreakpoint.updateUI();
          }
        }
      }
    }
    fireBreakpointsChanged();
  }

  /**
   * Tells listeners (eg {@link com.google.gct.idea.debugger.ui.CloudDebugHistoricalSnapshots} that breakpoints have changed.
   */
  public void fireBreakpointsChanged() {
    SwingUtilities.invokeLater(new Runnable() {
      @Override
      public void run() {
        //fire position changed
        for (CloudBreakListChanged listener : myBreakpointListChangedListeners) {
          listener.onBreakpointListChanged();
        }
      }
    });
  }

  @Override
  public void registerAdditionalActions(@NotNull DefaultActionGroup leftToolbar, @NotNull DefaultActionGroup topToolbar,
                                        @NotNull DefaultActionGroup settings) {
    ActionManager manager = ActionManager.getInstance();
    leftToolbar.add(new SaveAndExitAction(), new Constraints(Anchor.AFTER, IdeActions.ACTION_STOP_PROGRAM));

    leftToolbar.remove(manager.getAction(IdeActions.ACTION_RERUN));
    leftToolbar.remove(manager.getAction(IdeActions.ACTION_STOP_PROGRAM));
    leftToolbar.remove(manager.getAction(XDebuggerActions.RESUME));
    leftToolbar.remove(manager.getAction(XDebuggerActions.PAUSE));
    leftToolbar.remove(manager.getAction(XDebuggerActions.MUTE_BREAKPOINTS));

    topToolbar.remove(manager.getAction(XDebuggerActions.STEP_OVER));
    topToolbar.remove(manager.getAction(XDebuggerActions.STEP_INTO));
    topToolbar.remove(manager.getAction(XDebuggerActions.FORCE_STEP_INTO));
    topToolbar.remove(manager.getAction(XDebuggerActions.STEP_OUT));
    topToolbar.remove(manager.getAction(XDebuggerActions.RUN_TO_CURSOR));
    topToolbar.remove(manager.getAction(XDebuggerActions.EVALUATE_EXPRESSION));
  }

  @Override
  @NotNull
  public XDebugTabLayouter createTabLayouter() {
    final CloudDebugProcessHandler handler = (CloudDebugProcessHandler)getProcessHandler();

    return new XDebugTabLayouter() {
      @Override
      public void registerAdditionalContent(@NotNull RunnerLayoutUi layout) {
        layout.removeContent(layout.findContent(DebuggerContentInfo.WATCHES_CONTENT), false);

        Content content = layout.findContent(DebuggerContentInfo.FRAME_CONTENT);
        if (content != null) {
          layout.removeContent(content, false);
          layout.addContent(content, 0, PlaceInGrid.center, false);
        }

        content = layout.findContent(DebuggerContentInfo.VARIABLES_CONTENT);
        if (content != null) {
          layout.removeContent(content, false);
          layout.addContent(content, 0, PlaceInGrid.right, false);
        }

        CloudDebugHistoricalSnapshots timeline = new CloudDebugHistoricalSnapshots(handler);
        Content snapshots = layout
          .createContent(timeline.getTabTitle(), (ComponentWithActions)timeline, timeline.getTabTitle(), GoogleCloudToolsIcons.CLOUD, null);
        layout.addContent(snapshots, 0, PlaceInGrid.left, false);

        layout.getDefaults()
          .initFocusContent(DebuggerContentInfo.FRAME_CONTENT, LayoutViewOptions.STARTUP, new LayoutAttractionPolicy.FocusOnce(false));
      }
    };
  }

  public CloudDebugProcessState getProcessState() {
    return myProcessState;
  }

  private void addStashParameter(@NotNull GitHandler handler, @NotNull String stash) {
    GitVcs vcs = GitVcs.getInstance(getXDebugSession().getProject());
    if (vcs != null && GitVersionSpecialty.NEEDS_QUOTES_IN_STASH_NAME.existsIn(vcs.getVersion())) {
      handler.addParameters(GeneralCommandLine.inescapableQuote(stash));
    }
    else {
      handler.addParameters(stash);
    }
  }

  public static interface CloudBreakListChanged {
    void onBreakpointListChanged();
  }

  // These are used to hide unsupported actions.
  static interface XDebuggerActions {
    @NonNls String RESUME = "Resume";
    @NonNls String PAUSE = "Pause";

    @NonNls String STEP_OVER = "StepOver";
    @NonNls String STEP_INTO = "StepInto";
    @NonNls String FORCE_STEP_INTO = "ForceStepInto";
    @NonNls String STEP_OUT = "StepOut";

    @NonNls String RUN_TO_CURSOR = "RunToCursor";
    @NonNls String EVALUATE_EXPRESSION = "EvaluateExpression";
    @NonNls String MUTE_BREAKPOINTS = "XDebugger.MuteBreakpoints";
  }

  /**
   * The suspend context gives the debug session the information necessary to populate the stack and variables windows.
   */
  private static class MySuspendContext extends XSuspendContext {
    private final XExecutionStack myStack;

    public MySuspendContext(@NotNull XExecutionStack stack) {
      myStack = stack;
    }

    @Override
    public XExecutionStack getActiveExecutionStack() {
      return myStack;
    }

    @NotNull
    public XExecutionStack getSourceStack() {
      return myStack;
    }

    @Override
    public XExecutionStack[] getExecutionStacks() {
      return new XExecutionStack[]{
        getActiveExecutionStack(),
        getSourceStack()
      };
    }
  }

  private class SaveAndExitAction extends AnAction {
    public SaveAndExitAction() {
      super("Stop and Continue Later", "Exit debug mode and continue the debug session later.", GoogleCloudToolsIcons.CLOUD_DEBUGSAVEEXIT);
    }

    @Override
    public void update(AnActionEvent e) {
      e.getPresentation().setEnabled(myListBreakpointsJob != null);
    }

    @Override
    public void actionPerformed(AnActionEvent e) {
      ActionManager.getInstance().getAction(IdeActions.ACTION_STOP_PROGRAM).actionPerformed(e);
    }
  }
}
