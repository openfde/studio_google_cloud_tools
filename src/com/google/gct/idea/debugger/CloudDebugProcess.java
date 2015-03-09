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
import com.google.api.client.util.Maps;
import com.google.api.services.debugger.Debugger;
import com.google.api.services.debugger.model.*;
import com.google.gct.login.GoogleLogin;
import com.intellij.execution.process.ProcessHandler;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Key;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiJavaFile;
import com.intellij.psi.PsiManager;
import com.intellij.xdebugger.XDebugProcess;
import com.intellij.xdebugger.XDebugSession;
import com.intellij.xdebugger.XDebuggerManager;
import com.intellij.xdebugger.XSourcePosition;
import com.intellij.xdebugger.breakpoints.XBreakpoint;
import com.intellij.xdebugger.breakpoints.XBreakpointManager;
import com.intellij.xdebugger.evaluation.XDebuggerEditorsProvider;
import com.intellij.xdebugger.frame.XExecutionStack;
import com.intellij.xdebugger.frame.XSuspendContext;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.java.debugger.JavaDebuggerEditorsProvider;

import javax.swing.*;
import java.io.IOException;
import java.security.GeneralSecurityException;
import java.text.DateFormat;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.Timer;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Created by benwu on 2/9/15.
 */
public class CloudDebugProcess extends XDebugProcess {
  static final JsonFactory JSON_FACTORY = JacksonFactory.getDefaultInstance();
  Debugger myCloudDebuggerClient;
  String myDebugeeId;
  private volatile Timer myListBreakpointsJob = null;
  private volatile List<Breakpoint> myCurrentBreakpointList = new ArrayList<Breakpoint>();
  private volatile Breakpoint myCurrentBreakpoint = null;
  List<CloudBreakListChanged> myBreakpointListChangedListeners = new ArrayList<CloudBreakListChanged>();
  private final Map<String, XBreakpoint> myEnabledBreakpoints = new ConcurrentHashMap();

  protected CloudDebugProcess(@NotNull XDebugSession session) {
    super(session);
  }

  public List<Breakpoint> getCurrentBreakpointList() {
    return myCurrentBreakpointList;
  }

  public Breakpoint getCurrentBreakpoint() {
    return myCurrentBreakpoint;
  }

  public void setCurrentBreakpoint(String id) {
    if (myCurrentBreakpointList == null) {
      return;
    }
    Breakpoint bp = null;
    for(Breakpoint candidate : myCurrentBreakpointList) {
      if (candidate.getId().equals(id)) {
        bp = candidate;
        break;
      }
    }
    if (bp != null && (myCurrentBreakpoint == null || !myCurrentBreakpoint.getId().equals(bp.getId()))) {
      Date brokenTime = new Date(bp.getFinalTime().getSeconds() * 1000);
      DateFormat df = new SimpleDateFormat("hh:mm:ss zzz  (dd MMM yyyy)");
      myCurrentBreakpoint = bp;
      getSession().positionReached(new MySuspendContext(
        new CloudExecutionStack(getSession().getProject(), "Stack at " + df.format(brokenTime), bp.getStackFrames(), bp.getVariableTable())));
    }
  }

  public void initialize(String projectId, String debugeeId) {
    try {
      if (Strings.isNullOrEmpty(projectId) || Strings.isNullOrEmpty(debugeeId)) {
        return;
      }
      HttpTransport httpTransport = GoogleNetHttpTransport.newTrustedTransport();
      Credential credential = GoogleLogin.getInstance().getCredential();
      myCloudDebuggerClient = new Debugger.Builder(httpTransport, JSON_FACTORY, credential)
        .setRootUrl("https://www-googleapis-staging.sandbox.google.com").setApplicationName("Android Studio").build(); //"Android Studio"

      ListDebuggeesResponse debuggees = myCloudDebuggerClient.debuggees().list().setProject(projectId).execute();
      if (!Strings.isNullOrEmpty(debugeeId)) {
        myDebugeeId = debugeeId;
      }
      else {
        for (Debuggee debuggee : debuggees.getDebuggees()) {
          myDebugeeId = debuggee.getId();
          break;
        }
      }

      //1. query existing breakpoints and set them
      //2. kick off a worker to block and wait for debugging changes
      //3. on a debugging change, grab the first hit breakpoint and call positionReached
      CloudStackFrame.initializeLocations(getSession().getProject());
      setCurrentBreakPointsFromIDE();

      // Start breakpoints refresh job on first use.
      if (myListBreakpointsJob == null) {
        myListBreakpointsJob = new Timer("list breakpoints");
        myListBreakpointsJob.schedule(new TimerTask() {

          @Override
          public void run() {
            try {
              ListBreakpointsResponse response = myCloudDebuggerClient.debuggees().breakpoints().list(myDebugeeId)
                .setIncludeInactive(Boolean.TRUE).execute();
              setCurrentBreakpointsFromList(response.getBreakpoints());
            }
            catch (IOException ex) {

            }
          }
        }, 1000, 1000);
      }

    }
    catch (IOException ex) {
      System.out.println();
    }
    catch (GeneralSecurityException ex) {
      System.out.println();
    }
  }

  public void addListener(CloudBreakListChanged listener) {
    myBreakpointListChangedListeners.add(listener);
  }

  public void removeListener(CloudBreakListChanged listener) {
    myBreakpointListChangedListeners.remove(listener);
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
  public void startStepOver() {
  }

  @Override
  public void startStepInto() {
  }

  @Override
  public void startStepOut() {
  }

  @Override
  public void stop() {
    myListBreakpointsJob.cancel();
    myListBreakpointsJob = null;
  }

  @Override
  public void resume() {

  }

  @Override
  public void runToPosition(@NotNull XSourcePosition position) {
  }

  void setCurrentBreakpointsFromList(List<Breakpoint> currentList) {
    if (currentList != null) {
      Collections.sort(currentList, new Comparator<Breakpoint>() {
        @Override
        public int compare(Breakpoint o1, Breakpoint o2) {
          if (o2.getFinalTime() == null && o1.getFinalTime() != null) {
            return -1;
          }
          if (o2.getFinalTime() != null && o1.getFinalTime() == null) {
            return 1;
          }
          if (o2.getFinalTime() == null && o1.getFinalTime() == null) {
            return 0;
          }
          if (o1.getFinalTime().getSeconds().longValue() == o2.getFinalTime().getSeconds().longValue()) {
            if (o1.getFinalTime().getNanos().intValue() == o2.getFinalTime().getNanos().intValue()) {
              return 0;
            }
            return o1.getFinalTime().getNanos() < o2.getFinalTime().getNanos() ? -1 : 1;
          }
          return o1.getFinalTime().getSeconds() < o2.getFinalTime().getSeconds() ? -1 : 1;
        }
      });

      boolean changed = currentList.size() != myCurrentBreakpointList.size();
      if (!changed) {
        for (int i = 0; i < currentList.size(); i++) {
          changed = !currentList.get(i).getId().equals(myCurrentBreakpointList.get(i).getId());
          if (changed) break;
          changed = currentList.get(i).getIsFinalState() != myCurrentBreakpointList.get(i).getIsFinalState();
          if (changed) break;
        }
      }

      if (changed) {
        myCurrentBreakpointList = currentList;
        for (Breakpoint bp : currentList) {
          if (myEnabledBreakpoints.containsKey(bp.getId())
              && bp.getIsFinalState() == Boolean.TRUE
              && bp.getStackFrames() != null) {
            if (myCurrentBreakpoint == null) {
              //time to break!
              Date brokenTime = new Date(bp.getFinalTime().getSeconds() * 1000);
              DateFormat df = new SimpleDateFormat("hh:mm:ss zzz  (dd MMM yyyy)");
              myCurrentBreakpoint = bp;

              getSession().positionReached(new MySuspendContext(
                new CloudExecutionStack(getSession().getProject(), "Stack at "
                + df.format(brokenTime), bp.getStackFrames(), bp.getVariableTable())));
            }
            final XBreakpoint breakpointHit = myEnabledBreakpoints.get(bp.getId());
            SwingUtilities.invokeLater(new Runnable() {
              @Override
              public void run() {
                if (breakpointHit.isEnabled()) {
                  breakpointHit.setEnabled(false);
                }
              }
            });
            myEnabledBreakpoints.remove(bp.getId());
          }
        }
        SwingUtilities.invokeLater(new Runnable() {
          @Override
          public void run() {
            //fire pos changed
            for (CloudBreakListChanged listener : myBreakpointListChangedListeners) {
              listener.onBreakpointListChanged();
            }
          }
        });
      }
    }
  }

  void setCurrentBreakPointsFromIDE() {
    try {
      //first get the current set.
      ListBreakpointsResponse response = myCloudDebuggerClient.debuggees().breakpoints().list(myDebugeeId)
        .setIncludeInactive(Boolean.TRUE).execute();
      final List<Breakpoint> currentList = response.getBreakpoints();

      Map<String, Breakpoint> activeBreakpoints = Maps.newHashMap();

      for(Breakpoint bp : currentList) {
        if (bp.getIsFinalState() != Boolean.TRUE) {
          activeBreakpoints.put(bp.getLocation().getPath() + ":" + bp.getLocation().getLine().toString(), bp);
        }
      }

      myCurrentBreakpoint = null;
      myEnabledBreakpoints.clear();
      //now set new breakpoints.
      XBreakpointManager breakpointManager = XDebuggerManager.getInstance(getSession().getProject()).getBreakpointManager();
      for(XBreakpoint bp : breakpointManager.getAllBreakpoints()) {
        if (bp.getSourcePosition() == null) {
          continue;
        }
        PsiFile javaFile = PsiManager.getInstance(getSession().getProject()).findFile(bp.getSourcePosition().getFile());
        if (!(javaFile instanceof  PsiJavaFile)) {
          continue;
        }

        SourceLocation location = new SourceLocation();
        location.setPath(getCloudPathFromFile(getSession().getProject(), bp.getSourcePosition().getFile()));
        location.setLine(bp.getSourcePosition().getLine() + 1);
        Breakpoint oldBp = activeBreakpoints.get(location.getPath() + ":" + location.getLine().toString());
        if (oldBp != null) {
          myCloudDebuggerClient.debuggees()
            .breakpoints().delete(myDebugeeId, oldBp.getId());
        }

        Breakpoint cloudBreakPoint = new Breakpoint();
        cloudBreakPoint.setLocation(location);
        if (bp.getConditionExpression() != null) {
          cloudBreakPoint.setCondition(bp.getConditionExpression().getExpression());
        }

        SetBreakpointResponse addResponse = myCloudDebuggerClient.debuggees()
            .breakpoints().set(myDebugeeId, cloudBreakPoint).execute();

        if (addResponse != null && addResponse.getBreakpoint() != null &&
          !Strings.isNullOrEmpty(addResponse.getBreakpoint().getId())) {
          myEnabledBreakpoints.put(addResponse.getBreakpoint().getId(), bp);
        }
      }
    }
    catch(IOException e) {
    }
  }

  public static String getCloudPathFromFile(@Nullable Project project, @Nullable VirtualFile file) {
    if (file == null || project == null) {
      return null;
    }
    PsiFile javaFile = PsiManager.getInstance(project).findFile(file);
    if (!(javaFile instanceof  PsiJavaFile)) {
      return null;
    }
    return ((PsiJavaFile)javaFile).getPackageName().replace('.', '/') + "/" + javaFile.getName();
  }

  private static class MySuspendContext extends XSuspendContext {
    private XExecutionStack myStack;

    public MySuspendContext(XExecutionStack stack) {
      myStack = stack;
    }

    @Override
    public XExecutionStack getActiveExecutionStack() {
      return myStack;
    }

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

  public static interface CloudBreakListChanged {
    void onBreakpointListChanged();
  }
}
