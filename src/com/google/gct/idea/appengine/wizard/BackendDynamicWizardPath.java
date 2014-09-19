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

import com.android.tools.idea.templates.TemplateMetadata;
import com.android.tools.idea.wizard.*;
import com.google.common.collect.Lists;
import com.intellij.openapi.diagnostic.Logger;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.*;
import java.io.File;
import java.util.List;

import static com.android.tools.idea.wizard.ScopedStateStore.*;

public class BackendDynamicWizardPath extends DynamicWizardPath implements NewModuleDynamicPath {
  static final Key<String> KEY_MODULE_NAME = createKey(NewAppEngineModuleAction.ATTR_MODULE_NAME, Scope.PATH, String.class);
  static final Key<String> KEY_PACKAGE_NAME = createKey(TemplateMetadata.ATTR_PACKAGE_NAME, Scope.PATH, String.class);
  static final Key<String> KEY_CLIENT_MODULE_NAME = createKey(NewAppEngineModuleAction.ATTR_CLIENT_MODULE_NAME, Scope.PATH, String.class);
  static final Key<File> KEY_TEMPLATE_FILE = createKey("key_template_file", Scope.PATH, File.class);
  static final Key<TemplateMetadata> KEY_TEMPLATE_METADATA = createKey("key_template_metadata", Scope.PATH, TemplateMetadata.class);
  private static final Logger LOG = Logger.getInstance(BackendDynamicWizardPath.class);

  @Override
  protected void init() {
    LOG.info("================ init()");
    addStep(new BackendDynamicWizardStep());
  }

  @Override
  public void onPathStarted(boolean fromBeginning) {
    super.onPathStarted(fromBeginning);
  }

  @NotNull
  @Override
  public String getPathName() {
    return "New Backend Module Path";
  }

  @Override
  public boolean performFinishingActions() {
    // TODO: create the actual module here
    //Object moduleName = myWizardState.get(NewAppEngineModuleAction.ATTR_MODULE_NAME);
    //if (moduleName == null) {
    //  myWizardState.put(NewAppEngineModuleAction.ATTR_MODULE_NAME, myWizardState.get(NewProjectWizardState.ATTR_MODULE_NAME));
    //}
    NewAppEngineModuleAction
      .createModule(getProject(), myState.get(KEY_TEMPLATE_FILE), myState.get(KEY_MODULE_NAME), myState.get(KEY_PACKAGE_NAME),
                    myState.get(KEY_CLIENT_MODULE_NAME));
    return true;
  }

  @NotNull
  @Override
  public Iterable<ModuleTemplate> getModuleTemplates() {
    LOG.info("================ getModuleTemplates()");
    List<AppEngineTemplates.TemplateInfo> templates = AppEngineTemplates.getTemplates();
    List<ModuleTemplate> result = Lists.newArrayList();
    for (AppEngineTemplates.TemplateInfo template : templates) {
      String title = template.getMetadata().getTitle();
      String desc = template.getMetadata().getDescription();
      result.add(new BackendModuleTemplate(title, desc, null, template));
    }
    return result;
  }

  private static class BackendModuleTemplate implements ModuleTemplate {
    private final String myName;
    private final String myDescription;
    private final Icon myIcon;
    private final AppEngineTemplates.TemplateInfo myTemplateInfo;

    public BackendModuleTemplate(@NotNull String name,
                                 @NotNull String description,
                                 @Nullable Icon icon,
                                 @NotNull AppEngineTemplates.TemplateInfo templateInfo) {
      myName = name;
      myDescription = description;
      myIcon = icon;
      myTemplateInfo = templateInfo;
    }

    @Override
    public String getName() {
      return myName;
    }

    @Nullable
    @Override
    public String getDescription() {
      return myDescription;
    }

    @Nullable
    @Override
    public Icon getIcon() {
      return myIcon;
    }

    @Override
    public void updateWizardStateOnSelection(ScopedStateStore state) {
      LOG.info("================ updateWizardStateOnSelection(ScopedStateStore)");
      state.put(KEY_TEMPLATE_FILE, myTemplateInfo.getFile());
      state.put(KEY_TEMPLATE_METADATA, myTemplateInfo.getMetadata());
    }

    @Override
    public boolean isGalleryModuleType() {
      return false;
    }

    @Nullable
    @Override
    public FormFactorUtils.FormFactor getFormFactor() {
      return null;
    }
  }
}
