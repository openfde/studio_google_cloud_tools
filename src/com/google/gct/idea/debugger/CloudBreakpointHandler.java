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
import com.google.api.services.debugger.model.Breakpoint;
import com.google.api.services.debugger.model.SourceLocation;
import com.intellij.debugger.ui.breakpoints.BreakpointManager;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Key;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiJavaFile;
import com.intellij.psi.PsiManager;
import com.intellij.xdebugger.XDebuggerManager;
import com.intellij.xdebugger.breakpoints.XBreakpoint;
import com.intellij.xdebugger.breakpoints.XBreakpointHandler;
import com.intellij.xdebugger.breakpoints.XBreakpointManager;
import com.intellij.xdebugger.breakpoints.XLineBreakpoint;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.*;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The Cloud Debugger breakpoint handler is responsible for creating or deleting the breakpoints on the server.
 * It is responsible for creating local IDE representations given a server representation.
 * It stores a relationship between the local IDE representation and the server breakpoint and provides
 * methods for getting one given the other.
 * {@link XBreakpointHandler} is often called by intelliJ when the user enables or disables breakpoints.
 *
 * This class is threadsafe in that all operations can be called by multiple threads.
 *
 * Note there are three breakpoint types managed in the debugger and are named to avoid confusion:
 * xIDEBreakpoint : these are {@link XBreakpoint} types that intelliJ defines and are sealed.
 * cloudIDEBreakpoint: these are our IDE defined customized breakpoints
 *                    {@link com.google.gct.idea.debugger.CloudLineBreakpointType.CloudLineBreakpoint} with custom properties, etc.
 *                    It's confusing that there are two hierarchies for IDE breakpoints, but intelliJ does this
 *                    to control some base behavior.
 * serverBreakpoint: these are the {@link com.google.api.services.debugger.model.Breakpoint}
 *                    breakpoints our server gives us via the apiary api.
 */
public class CloudBreakpointHandler extends XBreakpointHandler<XLineBreakpoint<CloudLineBreakpointProperties>> {
  private static final Logger LOG = Logger.getInstance(CloudBreakpointHandler.class);

  private static final Key<String> CLOUD_ID = Key.create("CloudId");
  private final CloudDebugProcess myProcess;
  private final Map<String, XBreakpoint> myIDEBreakpoints = new ConcurrentHashMap<String, XBreakpoint>();
  private PsiManager myPsiManager;

  public CloudBreakpointHandler(@NotNull CloudDebugProcess process) {
    super(CloudLineBreakpointType.class);
    myProcess = process;
    setPsiManager(PsiManager.getInstance(myProcess.getXDebugSession().getProject()));
  }

  void setPsiManager(PsiManager psiManager) {
    myPsiManager = psiManager;
  }

  /**
   * registerBreakpoint is called by intelliJ when the user has enabled or created a new breakpoint.
   * It will create the server breakpoint.
   * @param xIDEBreakpoint breakpoint to register
   */
  @Override
  public void registerBreakpoint(@NotNull XLineBreakpoint<CloudLineBreakpointProperties> xIDEBreakpoint) {
    if (xIDEBreakpoint.getSourcePosition() == null || !xIDEBreakpoint.isEnabled() ||
        !(xIDEBreakpoint.getType() instanceof  CloudLineBreakpointType)) {
      return;
    }
    com.intellij.debugger.ui.breakpoints.Breakpoint cloudIDEBreakpoint = BreakpointManager.getJavaBreakpoint(xIDEBreakpoint);
    if (!(cloudIDEBreakpoint instanceof CloudLineBreakpointType.CloudLineBreakpoint)) {
      LOG.error("breakpoint was not of the correct type to create on the cloud.  It was not a CloudLineBreakpoint");
      return;
    }

    final CloudLineBreakpointType.CloudLineBreakpoint cloudIDELineBreakpoint =
                                                        (CloudLineBreakpointType.CloudLineBreakpoint)cloudIDEBreakpoint;
    if (xIDEBreakpoint.getProperties().isCreatedByServer()) {
      // This newly created IDE breakpoint could be the result of syncing with the server state, in which case, there is nothing
      // to do.  Just return.
      // Note that we need to implement this flag as a transient property because this method gets called during construction.
      return;
    }

    PsiFile javaFile = myPsiManager.findFile(xIDEBreakpoint.getSourcePosition().getFile());
    if (!(javaFile instanceof PsiJavaFile)) {
      return;
    }
    SourceLocation location = new SourceLocation();
    location.setPath(CloudDebugProcess.getCloudPathFromJavaFile((PsiJavaFile)javaFile));
    location.setLine(xIDEBreakpoint.getSourcePosition().getLine() + 1);

    // Delete old breakpoints at this location.
    List<Breakpoint> currentList = myProcess.getProcessState().getCurrentServerBreakpointList();
    for(Breakpoint serverBreakpoint : currentList) {
      if (serverBreakpoint.getIsFinalState() != Boolean.TRUE
          && serverBreakpoint.getLocation().getLine() != null && serverBreakpoint.getLocation().getLine().equals(location.getLine())
          && !Strings.isNullOrEmpty(serverBreakpoint.getLocation().getPath())
          && serverBreakpoint.getLocation().getPath().equals(location.getPath())) {
        myProcess.getProcessState().deleteBreakpoint(serverBreakpoint.getId());
      }
    }

    Breakpoint serverNewBreakpoint = new Breakpoint();
    serverNewBreakpoint.setLocation(location);
    if (xIDEBreakpoint.getConditionExpression() != null) {
      serverNewBreakpoint.setCondition(xIDEBreakpoint.getConditionExpression().getExpression());
    }

    List<String> watches = cloudIDELineBreakpoint.getWatchExpressions();
    if (watches != null) {
      serverNewBreakpoint.setExpressions(watches);
    }

    // The breakpoint will enter error state asynchronously.  For now, we state that its verified.
    cloudIDELineBreakpoint.setVerified(true);
    cloudIDELineBreakpoint.setErrorMessage(null);
    String id = myProcess.getProcessState().setBreakpoint(serverNewBreakpoint, new CloudDebugProcessState.BreakpointErrorHandler() {
      @Override
      public void handleError(String errorMessage) {
        cloudIDELineBreakpoint.setErrorMessage(errorMessage);
      }
    });
    cloudIDELineBreakpoint.updateUI();
    if (!Strings.isNullOrEmpty(id)) {
      xIDEBreakpoint.getProperties().setDisabledByServer(false);
      String oldId = xIDEBreakpoint.getUserData(CLOUD_ID);
      if (!Strings.isNullOrEmpty(oldId)) {
        myIDEBreakpoints.remove(oldId);
      }

      xIDEBreakpoint.putUserData(CLOUD_ID, id);
      myIDEBreakpoints.put(id, xIDEBreakpoint);
    }
  }

  /**
   * unregisterBreakpoint gets called by intelliJ when the user disable an enabled breakpoint.
   * @param xIDEBreakpoint
   * @param temporary determines whether <code>breakpoint</code> is unregistered forever or it may be registered again. This parameter may
   * be used for performance purposes. For example the breakpoint may be disabled rather than removed in the debugging engine if
   */
  @Override
  public void unregisterBreakpoint(@NotNull XLineBreakpoint<CloudLineBreakpointProperties> xIDEBreakpoint, boolean temporary) {
    // If the state was set to disabled as a result of a server update, then we do not need to update the server side.
    if (xIDEBreakpoint.getProperties().isDisabledByServer()) {
      return;
    }
    String breakpointId = xIDEBreakpoint.getUserData(CLOUD_ID);
    if (!Strings.isNullOrEmpty(breakpointId)) {
      assert breakpointId != null;
      myProcess.getProcessState().deleteBreakpoint(breakpointId);
    }
    else {
      LOG.warn("could not delete breakpoint because it was not added through the cloud handler.");
    }
  }

  @Nullable
  public XBreakpoint getEnabledXBreakpoint(@NotNull Breakpoint serverBreakpoint) {
    XBreakpoint xIDEBreakpoint = getXBreakpoint(serverBreakpoint);
    return (xIDEBreakpoint == null || !xIDEBreakpoint.isEnabled()) ? null : xIDEBreakpoint;
  }

  @Nullable
  public XBreakpoint getXBreakpoint(@Nullable Breakpoint serverBreakpoint) {
    if (serverBreakpoint == null) {
      return null;
    }
    return myIDEBreakpoints.get(serverBreakpoint.getId());
  }

  /**
   * Called when new breakpoints are encountered in polling the server, this method possibly creates
   * local representations of those breakpoints if there isn't one already at that line.
   * @param serverBreakpoints
   */
  public void createIDERepresentationsIfNecessary(@NotNull final List<Breakpoint> serverBreakpoints) {
    boolean addedBreakpoint = false;
    for (Breakpoint serverBreakpoint : serverBreakpoints) {
      final Breakpoint finalServerBreakpoint = serverBreakpoint;
      if (finalServerBreakpoint.getIsFinalState() == Boolean.TRUE || myIDEBreakpoints.containsKey(finalServerBreakpoint.getId())) {
        continue;
      }

      Project currentProject = myProcess.getXDebugSession().getProject();
      final XBreakpointManager manager = XDebuggerManager.getInstance(myProcess.getXDebugSession().getProject()).getBreakpointManager();
      if (finalServerBreakpoint.getLocation() == null) {
        continue;
      }

      final VirtualFile file = CloudDebugProcess.getFileFromCloudPath(currentProject, finalServerBreakpoint.getLocation().getPath());
      final int line = finalServerBreakpoint.getLocation().getLine() - 1;
      if (file == null) {
        continue;
      }
      final XLineBreakpoint existingXIDEBreakpoint = manager.findBreakpointAtLine(CloudLineBreakpointType.getInstance(), file, line);
      if (existingXIDEBreakpoint != null && existingXIDEBreakpoint.isEnabled()) {
        continue;
      }
      if (existingXIDEBreakpoint != null) {
        ApplicationManager.getApplication().runWriteAction(new Runnable() {
          @Override
          public void run() {
            manager.removeBreakpoint(existingXIDEBreakpoint);
          }
        });
      }

      final CloudLineBreakpointProperties properties = new CloudLineBreakpointProperties();
      properties.setCreatedByServer(true);
      addedBreakpoint = true;
      ApplicationManager.getApplication().runWriteAction(new Runnable() {
        @Override
        public void run() {
          XLineBreakpoint<CloudLineBreakpointProperties> newXIDEBreakpoint =
            manager.addLineBreakpoint(CloudLineBreakpointType.getInstance(), file.getUrl(), line, properties);

          newXIDEBreakpoint.putUserData(CLOUD_ID, finalServerBreakpoint.getId());
          myIDEBreakpoints.put(finalServerBreakpoint.getId(), newXIDEBreakpoint);

          //condition, watches
          if (!Strings.isNullOrEmpty(finalServerBreakpoint.getCondition())) {
            newXIDEBreakpoint.setCondition(finalServerBreakpoint.getCondition());
          }

          if (finalServerBreakpoint.getExpressions() != null && finalServerBreakpoint.getExpressions().size() > 0) {
            newXIDEBreakpoint.getProperties()
              .setWatchExpressions(finalServerBreakpoint.getExpressions()
                                     .toArray(new String[finalServerBreakpoint.getExpressions().size()]));
          }

          // after this, changes in the UI will cause a re-register on the server.
          newXIDEBreakpoint.getProperties().setCreatedByServer(false);
          com.intellij.debugger.ui.breakpoints.Breakpoint cloudIDEBreakpoint = BreakpointManager.getJavaBreakpoint(newXIDEBreakpoint);
          if (cloudIDEBreakpoint instanceof CloudLineBreakpointType.CloudLineBreakpoint) {
            CloudLineBreakpointType.CloudLineBreakpoint cloudIDELineBreakpoint =
              (CloudLineBreakpointType.CloudLineBreakpoint)cloudIDEBreakpoint;
            cloudIDELineBreakpoint.setVerified(true);
            cloudIDELineBreakpoint.setErrorMessage(null);
            cloudIDELineBreakpoint.updateUI();
          }
        }
      });
    }

    if (addedBreakpoint) {
      // If we added a new breakpoint, the snapshot list needs to be refreshed.
      // However, since adding is async depending on the ability to invoke a write action,
      // we want to queue the refresh after all the write actions we just did.
      ApplicationManager.getApplication().runWriteAction(new Runnable() {
        @Override
        public void run() {
          myProcess.fireBreakpointsChanged();
        }
      });
    }
  }

  /**
   * Called when the user "reactivates" an existing snapshot to create a new breakpoint, this clones state
   * into a new breakpoint.
   * It is different from "createIDERepresentationsIfNecessary" in the following respects:
   * 1. it only operates on final state breakpoints.
   * 2. it always clones them into a new IDE breakpoint
   * 3. it does not set "created by server = true", so when control flow comes back into register, it will register with the server.
   * @param serverBreakpoints
   */
  public void cloneToNewBreakpoints(@NotNull final List<Breakpoint> serverBreakpoints) {
    for (Breakpoint serverBreakpoint : serverBreakpoints) {
      if (serverBreakpoint.getIsFinalState() != Boolean.TRUE) {
        continue;
      }

      Project currentProject = myProcess.getXDebugSession().getProject();
      final XBreakpointManager manager = XDebuggerManager.getInstance(myProcess.getXDebugSession().getProject()).getBreakpointManager();
      if (serverBreakpoint.getLocation() == null) {
        continue;
      }

      final VirtualFile file = CloudDebugProcess.getFileFromCloudPath(currentProject, serverBreakpoint.getLocation().getPath());
      final int line = serverBreakpoint.getLocation().getLine() - 1;
      if (file == null) {
        continue;
      }

      final XLineBreakpoint existing = manager.findBreakpointAtLine(CloudLineBreakpointType.getInstance(), file, line);
      if (existing != null) {
        ApplicationManager.getApplication().runWriteAction(new Runnable() {
          @Override
          public void run() {
            manager.removeBreakpoint(existing);
          }
        });
      }

      final CloudLineBreakpointProperties properties = new CloudLineBreakpointProperties();
      final Breakpoint finalserverBreakpoint = serverBreakpoint;
      ApplicationManager.getApplication().runWriteAction(new Runnable() {
        @Override
        public void run() {
          XLineBreakpoint<CloudLineBreakpointProperties> newxIDEBreakpoint =
            manager.addLineBreakpoint(CloudLineBreakpointType.getInstance(), file.getUrl(), line, properties);

          //condition, watches
          if (!Strings.isNullOrEmpty(finalserverBreakpoint.getCondition())) {
            newxIDEBreakpoint.setCondition(finalserverBreakpoint.getCondition());
          }

          if (finalserverBreakpoint.getExpressions() != null && finalserverBreakpoint.getExpressions().size() > 0) {
            newxIDEBreakpoint.getProperties()
              .setWatchExpressions(finalserverBreakpoint.getExpressions()
                                     .toArray(new String[finalserverBreakpoint.getExpressions().size()]));
          }
        }
      });
    }
  }

  /**
   * Called when the server records a new snapshot, we find the IDE representation and disable it.
   * @param serverBreakpoint
   */
  public void setStateToDisabled(@NotNull Breakpoint serverBreakpoint) {
    final XBreakpoint xIDEBreakpoint = myIDEBreakpoints.get(serverBreakpoint.getId());
    if (xIDEBreakpoint != null && xIDEBreakpoint.getProperties() instanceof  CloudLineBreakpointProperties) {
      CloudLineBreakpointProperties properties = (CloudLineBreakpointProperties)xIDEBreakpoint.getProperties();
      properties.setDisabledByServer(true);
      SwingUtilities.invokeLater(new Runnable() {
        @Override
        public void run() {
          xIDEBreakpoint.setEnabled(false);
        }
      });
    }
  }

  /**
   * Called when the user deletes a snapshot from the snapshot list.
   * @param serverBreakpoint
   */
  public void deleteBreakpoint(@NotNull Breakpoint serverBreakpoint) {
    if (serverBreakpoint.getIsFinalState() != Boolean.TRUE) {
      setStateToDisabled(serverBreakpoint);
    }
    myProcess.getProcessState().deleteBreakpoint(serverBreakpoint.getId());
  }

  /**
   * Called when the user double clicks a pending breakpoint.  We find the local IDE representation and navigate to its
   * line of code.
   * @param serverBreakpoint
   */
  public void navigateTo(@NotNull Breakpoint serverBreakpoint) {
    final XBreakpoint xIDEBreakpoint = myIDEBreakpoints.get(serverBreakpoint.getId());
    if (xIDEBreakpoint != null && xIDEBreakpoint.getSourcePosition() != null
        && myProcess.getXDebugSession() != null) {
      xIDEBreakpoint.getSourcePosition().createNavigatable(myProcess.getXDebugSession().getProject()).navigate(true);
    }
  }
}
