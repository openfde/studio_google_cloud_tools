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
import com.google.gct.idea.debugger.actions.ToggleSnapshotLocation;
import com.google.gct.idea.debugger.ui.BreakpointConfigurationPanel;
import com.google.gct.idea.util.GctBundle;
import com.intellij.debugger.engine.DebuggerUtils;
import com.intellij.debugger.ui.breakpoints.Breakpoint;
import com.intellij.debugger.ui.breakpoints.JavaBreakpointType;
import com.intellij.debugger.ui.breakpoints.LineBreakpoint;
import com.intellij.execution.impl.RunManagerImpl;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.EditorFactory;
import com.intellij.openapi.editor.event.EditorFactoryEvent;
import com.intellij.openapi.editor.event.EditorFactoryListener;
import com.intellij.openapi.editor.ex.util.EditorUtil;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.fileTypes.StdFileTypes;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Ref;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.*;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.util.Processor;
import com.intellij.xdebugger.XDebuggerUtil;
import com.intellij.xdebugger.breakpoints.XBreakpoint;
import com.intellij.xdebugger.breakpoints.XBreakpointType;
import com.intellij.xdebugger.breakpoints.XLineBreakpoint;
import com.intellij.xdebugger.breakpoints.XLineBreakpointType;
import com.intellij.xdebugger.breakpoints.ui.XBreakpointCustomPropertiesPanel;
import com.intellij.xdebugger.breakpoints.ui.XBreakpointGroupingRule;
import com.intellij.xdebugger.evaluation.XDebuggerEditorsProvider;
import icons.GoogleCloudToolsIcons;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.java.debugger.JavaDebuggerEditorsProvider;

import javax.swing.*;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.Arrays;
import java.util.List;

/**
 * CloudLineBreakpointType defines our custom line breakpoint.  It adds properties for custom watches and controls
 * when its valid to add a cloud breakpoint instead of the normal java breakpoint.
 */
public class CloudLineBreakpointType extends XLineBreakpointType<CloudLineBreakpointProperties> implements JavaBreakpointType, Disposable {
  public CloudLineBreakpointType() {
    super("cloud-snapshotlocation", GctBundle.getString("clouddebug.breakpoint.description"));

    // We listen on mouse events to calculate the line where we should add a cloud breakpoint in our right click menu action.
    EditorFactory.getInstance().addEditorFactoryListener(new EditorFactoryListener() {
      private MyMouseAdapter myMouseAdapter;
      @Override
      public void editorCreated(@NotNull EditorFactoryEvent event) {
        if (event.getEditor().getGutter() instanceof Component) {
          Component gutterComponent = (Component)event.getEditor().getGutter();
          myMouseAdapter = new MyMouseAdapter(event.getEditor());
          gutterComponent.addMouseListener(myMouseAdapter);
        }
      }

      @Override
      public void editorReleased(@NotNull EditorFactoryEvent event) {
        if (myMouseAdapter != null && event.getEditor().getGutter() instanceof Component) {
          Component gutterComponent = (Component)event.getEditor().getGutter();
          gutterComponent.removeMouseListener(myMouseAdapter);
        }
      }
    }, this);
  }

  static class MyMouseAdapter extends MouseAdapter {
    private final Editor myEditor;
    public MyMouseAdapter(Editor editor) {
      myEditor = editor;
    }
    @Override
    public void mousePressed(MouseEvent e) {
      if (e.isPopupTrigger()) {
          // We should see if we can get JB to make this information public from the Gutter so we don't have to calculate it.
          myEditor.putUserData(ToggleSnapshotLocation.POPUP_LINE,
                               new Integer(EditorUtil.yPositionToLogicalLine(myEditor, e.getPoint())));
      }
      else {
        myEditor.putUserData(ToggleSnapshotLocation.POPUP_LINE, null);
      }
    }
  }

  @Override
  public List<XBreakpointGroupingRule<XLineBreakpoint<CloudLineBreakpointProperties>, ?>> getGroupingRules() {
    return XDebuggerUtil.getInstance().getGroupingByFileRuleAsList();
  }

  @Nullable
  @Override
  public CloudLineBreakpointProperties createProperties() {
    return new CloudLineBreakpointProperties();
  }

  @Nullable
  @Override
  public CloudLineBreakpointProperties createBreakpointProperties(@NotNull VirtualFile file, int line) {
    return new CloudLineBreakpointProperties();
  }

  @NotNull
  @Override
  public Breakpoint createJavaBreakpoint(Project project, XBreakpoint breakpoint) {
    CloudLineBreakpoint lineBreakpoint = new CloudLineBreakpoint(project, breakpoint);
    lineBreakpoint.init();
    return lineBreakpoint;
  }

  @Override
  public int getPriority() {
    return 101;
  }

  @Override
  public boolean isAddBreakpointButtonVisible() {
    return false;
  }

  @Override
  public final boolean isSuspendThreadSupported() {
    return false;
  }

  @Override
  @Nullable
  public XBreakpointCustomPropertiesPanel<XLineBreakpoint<CloudLineBreakpointProperties>> createCustomPropertiesPanel() {
    return new BreakpointConfigurationPanel(this);
  }

  @Nullable
  @Override
  public final XDebuggerEditorsProvider getEditorsProvider(@NotNull XLineBreakpoint<CloudLineBreakpointProperties> breakpoint,
                                                           @NotNull Project project) {
    return new JavaDebuggerEditorsProvider();
  }

  /**
   * We can only place a cloud breakpoint on a line if:
   * 1) Its normally ok to do so with a java breakpoint.
   * 2) The selected run config is a cloud debugger runconfig.
   * @param file
   * @param line
   * @param project
   * @return
   */
  @Override
  public final boolean canPutAt(@NotNull final VirtualFile file, final int line, @NotNull Project project) {
    RunManagerImpl runManager = RunManagerImpl.getInstanceImpl(project);
    if (runManager.getSelectedConfiguration() == null ||
        !(runManager.getSelectedConfiguration().getConfiguration() instanceof CloudDebugRunConfiguration)) {
      return false;
    }

    // Most of this code is reused from java linebreakpoint.
    final PsiFile psiFile = PsiManager.getInstance(project).findFile(file);
    if (psiFile == null || psiFile.getVirtualFile().getFileType() == StdFileTypes.XHTML) {
      return false;
    }

    if (!StdFileTypes.CLASS.equals(psiFile.getFileType()) && !DebuggerUtils.isBreakpointAware(psiFile)) {
      return false;
    }

    final Document document = FileDocumentManager.getInstance().getDocument(file);
    final Ref<Class<? extends CloudLineBreakpointType>> result = Ref.create();
    assert document != null;
    XDebuggerUtil.getInstance().iterateLine(project, document, line, new Processor<PsiElement>() {
      @Override
      public boolean process(PsiElement element) {
        // avoid comments
        if ((element instanceof PsiWhiteSpace) || (PsiTreeUtil.getParentOfType(element, PsiComment.class, false) != null)) {
          return true;
        }
        PsiElement parent = element;
        while(element != null) {
          // skip modifiers
          if (element instanceof PsiModifierList) {
            element = element.getParent();
            continue;
          }

          final int offset = element.getTextOffset();
          if (offset >= 0) {
            assert document != null;
            if (document.getLineNumber(offset) != line) {
              break;
            }
          }
          parent = element;
          element = element.getParent();
        }

        if(parent instanceof PsiMethod) {
          assert document != null;
          if (parent.getTextRange().getEndOffset() >= document.getLineEndOffset(line)) {
            PsiCodeBlock body = ((PsiMethod)parent).getBody();
            if (body != null) {
              PsiStatement[] statements = body.getStatements();
              if (statements.length > 0 && document.getLineNumber(statements[0].getTextOffset()) == line) {
                result.set(CloudLineBreakpointType.class);
              }
            }
          }
        }
        else {
          result.set(CloudLineBreakpointType.class);
        }
        return true;
      }
    });
    return result.get() == getClass();
  }

  @NotNull
  @Override
  public Icon getEnabledIcon() {
    return GoogleCloudToolsIcons.CLOUD_BREAKPOINT;
  }

  @NotNull
  @Override
  public Icon getDisabledIcon() {
    return GoogleCloudToolsIcons.CLOUD_BREAKPOINT_DISABLED;
  }

  public static CloudLineBreakpointType getInstance() {
    return XBreakpointType.EXTENSION_POINT_NAME.findExtension(CloudLineBreakpointType.class);
  }

  @Override
  public void dispose() {
  }

  public static class CloudLineBreakpoint extends LineBreakpoint {
    private boolean myIsVerified = false;
    private String myErrorMessage = null;

    public CloudLineBreakpoint(Project project, XBreakpoint xBreakpoint) {
      super(project, xBreakpoint);
    }

    @Override
    protected Icon getSetIcon(boolean isMuted) {
      if (!Strings.isNullOrEmpty(myErrorMessage)) {
        return GoogleCloudToolsIcons.CLOUD_BREAKPOINT_ERROR;
      }
      if (myIsVerified) {
        return GoogleCloudToolsIcons.CLOUD_BREAKPOINT_CHECKED;
      }
      return GoogleCloudToolsIcons.CLOUD_BREAKPOINT;
    }

    @Nullable
    public List<String> getWatchExpressions() {
      CloudLineBreakpointProperties properties = (CloudLineBreakpointProperties)getXBreakpoint().getProperties();
      if (properties.getWatchExpressions() != null && properties.getWatchExpressions().length > 0) {
        return Arrays.asList(properties.getWatchExpressions());
      }
      return null;
    }

    @Override
    protected Icon getDisabledIcon(boolean isMuted) {
      return GoogleCloudToolsIcons.CLOUD_BREAKPOINT_DISABLED;
    }

    public void setVerified(boolean isVerified) {
      myIsVerified = isVerified;
    }

    public boolean hasError() {
      return !Strings.isNullOrEmpty(getErrorMessage());
    }
    public String getErrorMessage() {
      return myErrorMessage;
    }

    public void setErrorMessage(String errorMessage) {
      myErrorMessage = errorMessage;
    }
  }
}
