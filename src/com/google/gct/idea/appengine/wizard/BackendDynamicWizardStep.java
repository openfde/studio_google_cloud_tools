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
import com.android.tools.idea.wizard.DynamicWizardStep;
import com.android.tools.idea.wizard.ScopedStateStore.Key;
import com.google.common.base.Preconditions;
import com.google.common.base.Strings;
import com.google.common.collect.Lists;
import com.intellij.ide.BrowserUtil;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.module.ModuleManager;
import com.intellij.openapi.roots.ModuleRootManager;
import com.intellij.psi.PsiNameHelper;
import com.intellij.ui.CollectionComboBoxModel;
import com.intellij.ui.ColoredListCellRenderer;
import com.intellij.ui.components.JBLabel;
import com.intellij.util.ui.UIUtil;
import org.jetbrains.android.dom.manifest.Manifest;
import org.jetbrains.android.facet.AndroidFacet;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.*;
import javax.swing.event.HyperlinkEvent;
import javax.swing.event.HyperlinkListener;
import java.awt.*;
import java.io.File;
import java.util.List;
import java.util.Set;

// TODO: need to load data from template.xml file (located in resources/client templates). see the ATTR_* constant strings
public class BackendDynamicWizardStep extends DynamicWizardStep {
  private static final Logger LOG = Logger.getInstance(BackendDynamicWizardStep.class);

  private JPanel myRootPane;
  private JTextField myPackageNameField;
  private JTextField myModuleNameField;
  private JComboBox myClientModuleCombo;
  private JBLabel myValidationStatus;
  private JEditorPane myModuleDescriptionText;
  private JPanel myDocPanel;

  @Override
  public void init() {
    LOG.info("================ init()");

    List<Module> clientModules = Lists.newArrayList();
    Module[] modules = ModuleManager.getInstance(getProject()).getModules();
    for (Module module : modules) {
      if (AndroidFacet.getInstance(module) != null && ModuleRootManager.getInstance(module).getContentRoots().length > 0) {
        clientModules.add(module);
        if (myState.get(BackendDynamicWizardPath.KEY_MODULE_NAME) == null) {
          myState.put(BackendDynamicWizardPath.KEY_CLIENT_MODULE_NAME, module.getName());
        }
      }
    }
    myClientModuleCombo.setModel(new CollectionComboBoxModel(clientModules));
    myClientModuleCombo.setRenderer(new AndroidModuleListCellRenderer());

    myModuleDescriptionText.setContentType(UIUtil.HTML_MIME);
    myModuleDescriptionText.putClientProperty(JEditorPane.HONOR_DISPLAY_PROPERTIES, Boolean.TRUE);
    myModuleDescriptionText.setFont(UIManager.getFont("Label.font"));
    myModuleDescriptionText.setOpaque(false);
    myModuleDescriptionText.setEditable(false);
    myModuleDescriptionText.setMargin(new Insets(4, 0, 0, 0));
    myModuleDescriptionText.addHyperlinkListener(new HyperlinkListener() {
      @Override
      public void hyperlinkUpdate(HyperlinkEvent e) {
        if (e.getEventType() == HyperlinkEvent.EventType.ACTIVATED) {
          BrowserUtil.browse(e.getURL().toString());
        }
      }
    });

    TemplateMetadata metadata = myState.get(BackendDynamicWizardPath.KEY_TEMPLATE_METADATA);
    Parameter docUrlParam = metadata.getParameter(NewAppEngineModuleAction.ATTR_DOC_URL);
    // TODO: should doc url params be optional?
    String linkText = metadata.getTitle();
    String linkUrl = docUrlParam.initial;
    Preconditions.checkState(!Strings.isNullOrEmpty(linkText), "Doc URL display text must not be null or empty.");
    Preconditions.checkState(!Strings.isNullOrEmpty(linkUrl), "Doc URL must not be null or empty.");
    String hyperlink = String.format("<a href='%s'>\"%s\"</a>", linkUrl, linkText);
    myModuleDescriptionText.setText("<html><body>Check the " + hyperlink + " documentation for more " +
                                    "information about the contents of this backend module, and for " +
                                    "detailed instructions about connecting your Android app to this " +
                                    "backend.</body></html>");
    myDocPanel.setVisible(true);

    register(BackendDynamicWizardPath.KEY_MODULE_NAME, myModuleNameField);
    register(BackendDynamicWizardPath.KEY_PACKAGE_NAME, myPackageNameField);
    register(BackendDynamicWizardPath.KEY_CLIENT_MODULE_NAME, myClientModuleCombo);
  }

  /**
   * The second step in the update cycle. Takes the list of changed variables and uses them to recalculate any variables
   * which may depend on those changed values. Alternatively, a {@link com.android.tools.idea.wizard.ScopedDataBinder.ValueDeriver}
   * may be registered which will be called to update the value associated with a single key.
   *
   * @param modified set of the changed keys
   */
  @Override
  public void deriveValues(Set<Key> modified) {
    LOG.info("================ deriveValues(Set<Key>)");

    for (Key key : modified) {
      if (key.name.equals(BackendDynamicWizardPath.KEY_MODULE_NAME)) {
        // The module name text field contents have changed, so update the
        // package name so that it matches the new module name.
        final String oldPackageName = myPackageNameField.getText();
        final int lastDot = oldPackageName.lastIndexOf('.');
        final String newPackageName;
        if (lastDot >= 0) {
          newPackageName = oldPackageName.substring(0, lastDot + 1) + myModuleNameField.getText();
        }
        else {
          newPackageName = myModuleNameField.getText();
        }
        myPackageNameField.setText(newPackageName);
      }
    }
  }

  /**
   * Third step in the update cycle.
   * Validate the current input and return true if the current step is in a good state and the wizard can continue.
   * This function is automatically called whenever the user changes the value of a UI element.
   * Most subclasses will want to override this function and add custom validation.
   *
   * @return true if the current input is complete and consistent and the wizard can continue.
   */
  @Override
  public boolean validate() {
    LOG.info("================ validate()");

    myValidationStatus.setVisible(true);
    String moduleName = myModuleNameField.getText().trim();
    String packageName = myPackageNameField.getText().trim();
    if (moduleName.isEmpty()) {
      myValidationStatus.setText("Module name is empty.");
      return false;
    }
    if (ModuleManager.getInstance(getProject()).findModuleByName(moduleName) != null ||
        new File(getProject().getBasePath(), moduleName).exists()) {
      myValidationStatus.setText("Module " + moduleName + " already exists.");
      return false;
    }
    if (!PsiNameHelper.getInstance(getProject()).isQualifiedName(packageName)) {
      myValidationStatus.setText("Package name is invalid.");
      return false;
    }
    myValidationStatus.setVisible(false);
    return true;
  }

  @NotNull
  @Override
  public JComponent getComponent() {
    return myRootPane;
  }

  @Nullable
  @Override
  public JLabel getMessageLabel() {
    return myValidationStatus;
  }

  @NotNull
  @Override
  public String getStepName() {
    return "New Backend Module Step";
  }

  @Override
  public Icon getIcon() {
    // TODO: return an icon to display on the left?
    return null;
  }

  @Override
  public JComponent getPreferredFocusedComponent() {
    return myModuleNameField;
  }


  private static class AndroidModuleListCellRenderer extends ColoredListCellRenderer<Module> {
    @Override
    protected void customizeCellRenderer(JList list, Module value, int index, boolean selected, boolean hasFocus) {
      if (value == null) {
        return;
      }
      append(value.getName());
      AndroidFacet facet = AndroidFacet.getInstance(value);
      if (facet != null) {
        Manifest manifest = facet.getManifest();
        if (manifest != null) {
          String aPackage = manifest.getPackage().getValue();
          if (aPackage != null) {
            append(" (").append(aPackage).append(")");
          }
        }
      }
    }
  }
}