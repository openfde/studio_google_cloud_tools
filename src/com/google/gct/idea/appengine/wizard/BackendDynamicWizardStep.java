/*
 * Copyright (C) 2014 The Android Open Source Project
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
package com.google.gct.idea.appengine.wizard;

import com.android.tools.idea.templates.Parameter;
import com.android.tools.idea.templates.TemplateMetadata;
import com.android.tools.idea.wizard.*;
import com.android.tools.idea.wizard.ScopedStateStore.Key;
import com.google.common.base.Preconditions;
import com.google.common.base.Strings;
import com.google.common.collect.Lists;
import com.intellij.ide.BrowserUtil;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.module.ModuleManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.ModuleRootManager;
import com.intellij.openapi.util.IconLoader;
import com.intellij.psi.PsiNameHelper;
import com.intellij.ui.ColoredListCellRenderer;
import com.intellij.ui.JBColor;
import com.intellij.ui.components.JBLabel;
import com.intellij.util.ui.UIUtil;
import icons.AndroidIcons;
import icons.GoogleCloudToolsIcons;
import org.jetbrains.android.dom.manifest.Manifest;
import org.jetbrains.android.facet.AndroidFacet;
import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.*;
import javax.swing.event.HyperlinkEvent;
import javax.swing.event.HyperlinkListener;
import java.awt.*;
import java.io.File;
import java.util.List;
import java.util.Set;

public class BackendDynamicWizardStep extends DynamicWizardStepWithHeaderAndDescription {
  private static final JBColor CLOUD_BACKGROUND_COLOR = new JBColor(0x254A89, 0xFFFFFF);

  private JPanel myRootPane;
  private JTextField myPackageNameField;
  private JTextField myModuleNameField;
  private JComboBox myClientModuleCombo;
  private JEditorPane myModuleDescriptionText;

  public BackendDynamicWizardStep(@Nullable Disposable parentDisposable) {
    super("Configure your new AppEngine module", null, null, parentDisposable);
    setBodyComponent(myRootPane);
  }

  @Override
  public void init() {
    register(BackendDynamicWizardPath.KEY_MODULE_NAME, myModuleNameField);
    register(BackendDynamicWizardPath.KEY_PACKAGE_NAME, myPackageNameField);
    register(BackendDynamicWizardPath.KEY_CLIENT_MODULE_NAME, myClientModuleCombo);
    initClientModuleCombo();
    initModuleDescriptionText();
    getMessageLabel().setForeground(JBColor.red);
    super.init();
  }

  private void initClientModuleCombo() {
    assert getProject() != null;
    final DefaultComboBoxModel comboBoxModel = new DefaultComboBoxModel();
    final Module[] modules = ModuleManager.getInstance(getProject()).getModules();
    for (Module module : modules) {
      final AndroidFacet facet = AndroidFacet.getInstance(module);
      if (facet != null && ModuleRootManager.getInstance(module).getContentRoots().length > 0) {
        String moduleName = module.getName();
        if (facet.getManifest() != null) {
          final String packageName = facet.getManifest().getPackage().getValue();
          if (!Strings.isNullOrEmpty(packageName)) {
            moduleName += String.format(" (%s)", packageName);
          }
        }
        comboBoxModel.addElement(new ComboBoxItem(module, moduleName, 1, 1));
      }
    }
    myClientModuleCombo.setModel(comboBoxModel);
  }

  private void initModuleDescriptionText() {
    final TemplateMetadata metadata = myState.get(BackendDynamicWizardPath.KEY_TEMPLATE_METADATA);
    assert metadata != null;
    final Parameter docUrlParam = metadata.getParameter(NewAppEngineModuleAction.ATTR_DOC_URL);
    assert docUrlParam != null;
    myModuleDescriptionText.setContentType(UIUtil.HTML_MIME);
    myModuleDescriptionText.putClientProperty(JEditorPane.HONOR_DISPLAY_PROPERTIES, true);
    myModuleDescriptionText.setFont(UIManager.getFont("Label.font"));
    myModuleDescriptionText.addHyperlinkListener(new HyperlinkListener() {
      @Override
      public void hyperlinkUpdate(HyperlinkEvent e) {
        if (e.getEventType() == HyperlinkEvent.EventType.ACTIVATED) {
          BrowserUtil.browse(e.getURL().toString());
        }
      }
    });
    myModuleDescriptionText.setText(String.format("<html><body>Check the <a href='%s'>\"%s\"</a> documentation for more " +
                                                  "information about the contents of this backend module, and for " +
                                                  "detailed instructions about connecting your Android app to this " +
                                                  "backend.</body></html>", docUrlParam.initial, metadata.getTitle()));
  }

  private void initInvalidErrorText() {
    //myInvalidErrorText.setBorder(BorderFactory.createEmptyBorder(4, 0, 0, 0));

  }

  public void setFile(File file) {
    // TODO: remove this hack when Eugene fixes the bug
    myState.put(BackendDynamicWizardPath.KEY_TEMPLATE_FILE, file);
  }

  public void setMetadata(TemplateMetadata metadata) {
    // TODO: remove this hack when Eugene fixes the bug
    myState.put(BackendDynamicWizardPath.KEY_TEMPLATE_METADATA, metadata);
  }

  @Override
  public void deriveValues(Set<Key> modified) {
    super.deriveValues(modified);

    // TODO: figure out a better way to auto-fill the package name text field.
    //for (Key key : modified) {
    //  if (key.name.equals(BackendDynamicWizardPath.KEY_MODULE_NAME.name)) {
    //    // The module name text field contents have changed, so update the
    //    // package name so that it matches the new module name.
    //    final String oldPackageName = myPackageNameField.getText();
    //    final int lastDot = oldPackageName.lastIndexOf('.');
    //    final String newPackageName;
    //    if (lastDot >= 0) {
    //      newPackageName = oldPackageName.substring(0, lastDot + 1) + myModuleNameField.getText();
    //    }
    //    else {
    //      newPackageName = myModuleNameField.getText();
    //    }
    //    myPackageNameField.setText(newPackageName);
    //  }
    //}
  }

  @Override
  public boolean validate() {
    assert getProject() != null;
    final String moduleName = myModuleNameField.getText().trim();
    final String packageName = myPackageNameField.getText().trim();
    if (moduleName.isEmpty()) {
      setErrorHtml("Please enter a module name.");
      return false;
    } else if (ModuleManager.getInstance(getProject()).findModuleByName(moduleName) != null ||
               new File(getProject().getBasePath(), moduleName).exists()) {
      setErrorHtml(String.format("Module %s already exists.", moduleName));
      return false;
    } else if (!PsiNameHelper.getInstance(getProject()).isQualifiedName(packageName)) {
      setErrorHtml("Invalid package name: Package segment must be of non-zero length");
      return false;
    } else if (myClientModuleCombo.getSelectedItem() == null) {
      setErrorHtml("Please select a client Android module.");
      return false;
    }
    setErrorHtml("");
    return true;
  }

  //@NotNull
  //@Override
  //public JComponent getComponent() {
  //  return myRootPane;
  //}

  //@Nullable
  //@Override
  //public JBLabel getMessageLabel() {
  //  return null;
  //}

  @NotNull
  @Override
  public String getStepName() {
    return "New Backend Module Step";
  }

  @Override
  public JComponent getPreferredFocusedComponent() {
    return myModuleNameField;
  }

  @Nullable
  @Override
  protected JBColor getTitleTextColor() {
    return CLOUD_BACKGROUND_COLOR;
  }

  @Nullable
  @Override
  protected JComponent getHeader() {
    return DynamicWizardStep.createWizardStepHeader(CLOUD_BACKGROUND_COLOR, GoogleCloudToolsIcons.Cloud2,
      "New AppEngine Module");
  }
}