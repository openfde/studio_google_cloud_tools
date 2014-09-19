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

import com.android.annotations.VisibleForTesting;
import com.android.tools.idea.templates.Parameter;
import com.android.tools.idea.templates.TemplateMetadata;
import com.android.tools.idea.wizard.ComboBoxItem;
import com.android.tools.idea.wizard.DynamicWizardStep;
import com.android.tools.idea.wizard.DynamicWizardStepWithHeaderAndDescription;
import com.android.tools.idea.wizard.ScopedStateStore.Key;
import com.google.common.base.Splitter;
import com.google.common.base.Strings;
import com.google.common.collect.ImmutableSet;
import com.intellij.ide.BrowserUtil;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.module.ModuleManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.ModuleRootManager;
import com.intellij.psi.PsiNameHelper;
import com.intellij.ui.JBColor;
import com.intellij.util.ui.UIUtil;
import icons.GoogleCloudToolsIcons;
import org.jetbrains.android.facet.AndroidFacet;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.*;
import javax.swing.event.HyperlinkEvent;
import javax.swing.event.HyperlinkListener;
import java.io.File;
import java.util.Set;

public class NewCloudModuleDynamicWizardStep extends DynamicWizardStepWithHeaderAndDescription {
  private static final JBColor CLOUD_BACKGROUND_COLOR = new JBColor(0x254A89, 0xFFFFFF);

  private final Project myProject;
  private JPanel myRootPane;
  private JTextField myPackageNameField;
  private JTextField myModuleNameField;
  private JComboBox myClientModuleCombo;
  private JEditorPane myModuleDescriptionText;

  @VisibleForTesting
  static final String INVALID_FILENAME_CHARS = "[/\\\\?%*:|\"<>]";

  @VisibleForTesting
  static final Set<String> INVALID_MSFT_FILENAMES = ImmutableSet
    .of("con", "prn", "aux", "clock$", "nul", "com1", "com2", "com3", "com4", "com5", "com6", "com7", "com8", "com9", "lpt1", "lpt2",
        "lpt3", "lpt4", "lpt5", "lpt6", "lpt7", "lpt8", "lpt9", "$mft", "$mftmirr", "$logfile", "$volume", "$attrdef", "$bitmap", "$boot",
        "$badclus", "$secure", "$upcase", "$extend", "$quota", "$objid", "$reparse");


  public NewCloudModuleDynamicWizardStep(@NotNull Project project, @Nullable Disposable parentDisposable) {
    super("Configure your new AppEngine module", null, null, parentDisposable);
    setBodyComponent(myRootPane);
    myProject = project;
  }

  @Override
  public void onEnterStep() {
    super.onEnterStep();
    initClientModuleCombo();
    initModuleDescriptionText();
    getMessageLabel().setForeground(JBColor.red);
  }

  @Override
  public void init() {
    super.init();
    register(NewCloudModuleDynamicWizardPath.KEY_MODULE_NAME, myModuleNameField);
    register(NewCloudModuleDynamicWizardPath.KEY_PACKAGE_NAME, myPackageNameField);
    register(NewCloudModuleDynamicWizardPath.KEY_CLIENT_MODULE_NAME, myClientModuleCombo);
  }

  // TODO: allow the user to select an empty client module option
  private void initClientModuleCombo() {
    final Module[] modules = ModuleManager.getInstance(myProject).getModules();
    for (Module module : modules) {
      final AndroidFacet facet = AndroidFacet.getInstance(module);
      if (facet != null && ModuleRootManager.getInstance(module).getContentRoots().length > 0) {
        String moduleNameLabel = module.getName();
        if (facet.getManifest() != null) {
          final String packageName = facet.getManifest().getPackage().getValue();
          if (!Strings.isNullOrEmpty(packageName)) {
            moduleNameLabel += String.format(" (%s)", packageName);
          }
        }
        myClientModuleCombo.addItem(new ComboBoxItem(module.getName(), moduleNameLabel, 1, 1));
      }
    }
  }

  @Override
  public void deriveValues(Set<Key> modified) {
    super.deriveValues(modified);
    // TODO: figure out a good way to auto-fill the package name text field at the beginning of the step.
  }

  private void initModuleDescriptionText() {
    final TemplateMetadata metadata = myState.get(NewCloudModuleDynamicWizardPath.KEY_TEMPLATE_METADATA);
    assert metadata != null;
    final Parameter docUrlParam = metadata.getParameter(CloudModuleUtils.ATTR_DOC_URL);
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

  @Override
  public boolean validate() {
    final String moduleName = myState.get(NewCloudModuleDynamicWizardPath.KEY_MODULE_NAME);
    final String packageName = myState.get(NewCloudModuleDynamicWizardPath.KEY_PACKAGE_NAME);
    assert moduleName != null && packageName != null;
    if (moduleName.isEmpty()) {
      setErrorHtml("Please enter a module name.");
      return false;
    }
    if (!isValidModuleName(moduleName)) {
      setErrorHtml("Please enter a valid module name.");
      return false;
    }
    if (ModuleManager.getInstance(myProject).findModuleByName(moduleName) != null ||
        new File(myProject.getBasePath(), moduleName).exists()) {
      setErrorHtml(String.format("Module %s already exists.", moduleName));
      return false;
    }
    if (!PsiNameHelper.getInstance(myProject).isQualifiedName(packageName)) {
      setErrorHtml("Invalid package name: Package segment must be of non-zero length");
      return false;
    }
    setErrorHtml("");
    return true;
  }

  @VisibleForTesting
  static boolean isValidModuleName(@NotNull String moduleName) {
    if (!moduleName.replaceAll(INVALID_FILENAME_CHARS, "").equals(moduleName)) {
      return false;
    }
    for (String s : Splitter.on('.').split(moduleName)) {
      if (INVALID_MSFT_FILENAMES.contains(s.toLowerCase())) {
        return false;
      }
    }
    return true;
  }

  @NotNull
  @Override
  public String getStepName() {
    return "New Cloud Module Step";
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
    return DynamicWizardStep.createWizardStepHeader(CLOUD_BACKGROUND_COLOR, GoogleCloudToolsIcons.Cloud2, "New AppEngine Module");
  }
}