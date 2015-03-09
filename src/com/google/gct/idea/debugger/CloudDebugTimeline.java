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
import com.google.api.services.debugger.model.StackFrame;
import com.intellij.diagnostic.logging.AdditionalTabComponent;
import com.intellij.openapi.actionSystem.ActionGroup;
import com.intellij.openapi.actionSystem.ActionPlaces;
import com.intellij.ui.treeStructure.Tree;
import com.intellij.util.containers.Stack;
import com.intellij.xdebugger.XDebugSessionListener;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.*;
import javax.swing.event.TreeSelectionEvent;
import javax.swing.event.TreeSelectionListener;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.DefaultTreeModel;
import javax.swing.tree.TreePath;
import java.awt.*;
import java.text.DateFormat;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;

/**
 * Created by benwu on 2/25/15.
 */
public class CloudDebugTimeline extends AdditionalTabComponent implements XDebugSessionListener, CloudDebugProcess.CloudBreakListChanged {

  private Tree myCallTree;
  private CloudDebugProcess myProcess;

  public CloudDebugTimeline(CloudDebugProcessHandler processHandler) {
    super(new BorderLayout());
    myCallTree = new Tree();
    this.add(myCallTree);
    myProcess = processHandler.getProcess();
    myProcess.getSession().addSessionListener(this);
    myProcess.addListener(this);
    myCallTree.addTreeSelectionListener(new TreeSelectionListener() {
      @Override
      public void valueChanged(TreeSelectionEvent ae) {
        DefaultMutableTreeNode node = (DefaultMutableTreeNode) myCallTree.getLastSelectedPathComponent();
        if (node != null) {
          TreeModelItem item = (TreeModelItem)node.getUserObject();
          myProcess.setCurrentBreakpoint(item.myBp.getId());
        }
      }
    });
  }

  @NotNull
  @Override
  public String getTabTitle() {
    return "Cloud Debug Timeline";
  }

  @Override
  public JComponent getPreferredFocusableComponent() {
    return myCallTree;
  }

  @Nullable
  @Override
  public ActionGroup getToolbarActions() {
    return null;
  }

  @Nullable
  @Override
  public JComponent getSearchComponent() {
    return null;
  }

  @Nullable
  @Override
  public String getToolbarPlace() {
    return ActionPlaces.UNKNOWN;
  }

  @Nullable
  @Override
  public JComponent getToolbarContextComponent() {
    return null;
  }

  @Override
  public boolean isContentBuiltIn() {
    return false;
  }

  @Override
  public void dispose() {
  }

  @Override
  public void sessionPaused() {
    onBreakpointsChanged();
  }

  private void onBreakpointsChanged() {
    //read the list of bps and show them.
    List<Breakpoint> breakpointList = myProcess.getCurrentBreakpointList();
    final DefaultMutableTreeNode newRootNode = new DefaultMutableTreeNode("Timeline history...");
    DefaultMutableTreeNode mutableTreeNode = null;
    if (breakpointList != null) {
      for (Breakpoint bp: breakpointList) {
        if (bp.getFinalTime() == null || bp.getStackFrames() == null) continue;
        DefaultMutableTreeNode child = new DefaultMutableTreeNode(new TreeModelItem(bp));
        if (myProcess.getCurrentBreakpoint() != null &&
            bp.getId().equals(myProcess.getCurrentBreakpoint().getId())) mutableTreeNode = child;
        newRootNode.add(child);
      }
    }
    final DefaultMutableTreeNode selectedNode = mutableTreeNode;

    SwingUtilities.invokeLater(new Runnable() {
      @Override
      public void run() {
        myCallTree.setRootVisible(false);
        myCallTree.setModel(new DefaultTreeModel(newRootNode));
        if (selectedNode != null) {
          myCallTree.setSelectionPath(new TreePath(((DefaultTreeModel)myCallTree.getModel()).getPathToRoot(selectedNode)));
        }
      }
    });
  }

  @Override
  public void sessionResumed() {
  }

  @Override
  public void sessionStopped() {
  }

  @Override
  public void stackFrameChanged() {
  }

  @Override
  public void beforeSessionResume() {
  }

  @Override
  public void onBreakpointListChanged() {
    onBreakpointsChanged();
  }

  static class TreeModelItem {
    private Breakpoint myBp;

    public TreeModelItem(Breakpoint bp) {
      myBp = bp;
    }

    @Override
    public String toString() {
      Date brokenTime = new Date(myBp.getFinalTime().getSeconds() * 1000);
      DateFormat df = new SimpleDateFormat("hh:mm:ss zzz  (dd MMM yyyy)");
      java.util.List<StackFrame> frames = myBp.getStackFrames();
      String methodDesc = "";
      if (frames != null) {
        for(StackFrame f : frames) {
          String functionName = f.getFunction();
          int lastDot = f.getFunction().lastIndexOf('.');
          if (lastDot > 0 && lastDot < functionName.length() - 1) {
            functionName = functionName.substring(lastDot + 1);
          }
          if (!Strings.isNullOrEmpty(methodDesc)) methodDesc += "<--" + functionName;
          else methodDesc = functionName;
        }
      }
      return df.format(brokenTime) + " " + methodDesc;
    }
  }
}
