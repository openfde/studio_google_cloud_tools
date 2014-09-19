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
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.*;
import java.io.File;
import java.util.List;

import static com.android.tools.idea.wizard.ScopedStateStore.*;

public class NewCloudModuleDynamicWizardPath extends DynamicWizardPath implements NewModuleDynamicPath {
  static final Key<String> KEY_MODULE_NAME = createKey(CloudModuleUtils.ATTR_MODULE_NAME, Scope.PATH, String.class);
  static final Key<String> KEY_PACKAGE_NAME = WizardConstants.PACKAGE_NAME_KEY;
  static final Key<String> KEY_CLIENT_MODULE_NAME = createKey("clientModuleName", Scope.PATH, String.class);
  static final Key<File> KEY_TEMPLATE_FILE = createKey("templateFile", Scope.PATH, File.class);
  static final Key<TemplateMetadata> KEY_TEMPLATE_METADATA = createKey("templateMetadata", Scope.PATH, TemplateMetadata.class);

  private NewCloudModuleDynamicWizardStep step;

  @Override
  protected void init() {
    step = new NewCloudModuleDynamicWizardStep(myWizard.getDisposable());
    addStep(step);
    if (myState.get(KEY_MODULE_NAME) == null) {
      myState.put(KEY_MODULE_NAME, "");
    }
    if (myState.get(KEY_PACKAGE_NAME) == null) {
      myState.put(KEY_PACKAGE_NAME, "");
    }
  }

  @NotNull
  @Override
  public String getPathName() {
    return "New Backend Module Path";
  }

  @NotNull
  @Override
  public Iterable<ModuleTemplate> getModuleTemplates() {
    final List<CloudTemplateUtils.TemplateInfo> templates = CloudTemplateUtils.getTemplates();
    final List<ModuleTemplate> result = Lists.newArrayList();
    for (CloudTemplateUtils.TemplateInfo template : templates) {
      final String title = template.getMetadata().getTitle();
      final String description = template.getMetadata().getDescription();
      assert title != null && description != null;
      result.add(new NewCloudModuleTemplate(title, description, null, template, step));
    }
    return result;
  }

  @Override
  public boolean performFinishingActions() {
    final File templateFile = myState.get(KEY_TEMPLATE_FILE);
    final String newModuleName = myState.get(KEY_MODULE_NAME);
    final String packageName = myState.get(KEY_PACKAGE_NAME);
    final String clientModuleName = myState.get(KEY_CLIENT_MODULE_NAME);
    // TODO: is client module name allowed to be null and/or empty?
    assert getProject() != null && templateFile != null && newModuleName != null && packageName != null;
    CloudModuleUtils.createModule(getProject(), templateFile, newModuleName, packageName, clientModuleName);
    return true;
  }

  private static class NewCloudModuleTemplate implements ModuleTemplate {
    private final String myName;
    private final String myDescription;
    private final Icon myIcon;
    private final CloudTemplateUtils.TemplateInfo myTemplateInfo;
    private final NewCloudModuleDynamicWizardStep step;

    public NewCloudModuleTemplate(@NotNull String name,
                                  @NotNull String description,
                                  @Nullable Icon icon,
                                  @NotNull CloudTemplateUtils.TemplateInfo templateInfo,
                                  NewCloudModuleDynamicWizardStep step) {
      myName = name;
      myDescription = description;
      myIcon = icon;
      myTemplateInfo = templateInfo;
      this.step = step;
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
      File file = myTemplateInfo.getFile();
      TemplateMetadata metadata = myTemplateInfo.getMetadata();
      state.put(KEY_TEMPLATE_FILE, file);
      state.put(KEY_TEMPLATE_METADATA, metadata);
      step.setFile(file);
      step.setMetadata(metadata);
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
