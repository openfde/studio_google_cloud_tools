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
import com.google.api.services.debugger.Debugger;
import com.google.api.services.debugger.model.CloudRepoSourceContext;
import com.google.api.services.debugger.model.Debuggee;
import com.google.api.services.debugger.model.ListDebuggeesResponse;
import com.google.api.services.debugger.model.SourceContext;
import com.google.common.base.Strings;
import com.google.gct.idea.elysium.ProjectSelector;
import com.google.gct.idea.util.GctBundle;
import com.google.gct.login.GoogleLogin;
import com.intellij.dvcs.DvcsUtil;
import com.intellij.openapi.application.AccessToken;
import com.intellij.openapi.components.ServiceManager;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.openapi.ui.ValidationInfo;
import com.intellij.openapi.vcs.VcsException;
import com.intellij.openapi.vcs.changes.ChangeListManager;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.ui.DocumentAdapter;
import com.intellij.ui.JBColor;
import com.intellij.ui.components.JBLabel;
import git4idea.GitPlatformFacade;
import git4idea.GitUtil;
import git4idea.actions.BasicAction;
import git4idea.branch.GitBrancher;
import git4idea.changes.GitChangeUtils;
import git4idea.commands.GitHandlerUtil;
import git4idea.commands.GitLineHandler;
import git4idea.i18n.GitBundle;
import git4idea.repo.GitRepository;
import git4idea.repo.GitRepositoryManager;
import git4idea.ui.GitStashDialog;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.*;
import javax.swing.event.DocumentEvent;
import java.awt.*;
import java.awt.event.ActionEvent;
import java.awt.event.ActionListener;
import java.io.IOException;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * CloudAttachDialog shows a dialog allowing the user to select a module and debug.
 */
public class CloudAttachDialog extends DialogWrapper {
  private static final Logger LOG = Logger.getInstance(CloudAttachDialog.class);
  private static final JsonFactory JSON_FACTORY = JacksonFactory.getDefaultInstance();
  private static final String SYNC_TARGET = "__SYNC";

  private SyncStashAction mySyncStashAction;
  private Project myProject;
  private Debugger myCloudDebuggerClient = null;
  private String mySavedProjectId;
  private String mySavedDebugeeId;

  private ProjectSelector myElysiumProjectId;
  private JComboBox myDebugeeTarget;
  private JPanel myPanel;
  private JBLabel myWarningLabel;
  private JBLabel myWarningLabel2;
  private JButton mySyncStashButton;
  private GitRepository myTargetLocalRepo;

  public CloudAttachDialog(@NotNull Project project) {
    super(project, true);

    myProject = project;
    mySyncStashAction = new SyncStashAction();
    init();
    initValidation();
    setTitle(GctBundle.getString("clouddebug.attachtitle"));
    setOKButtonText("Attach");
    myWarningLabel.setVisible(false);
    myWarningLabel.setFont(new Font(myWarningLabel.getFont().getName(), Font.BOLD, myWarningLabel.getFont().getSize() - 1));
    myWarningLabel.setForeground(JBColor.RED);
    myWarningLabel2.setVisible(false);
    myWarningLabel2.setFont(new Font(myWarningLabel2.getFont().getName(), Font.PLAIN, myWarningLabel.getFont().getSize() - 1));

    try {
      HttpTransport httpTransport = GoogleNetHttpTransport.newTrustedTransport();
      Credential credential = GoogleLogin.getInstance().getCredential();
      myCloudDebuggerClient =
        new Debugger.Builder(httpTransport, JSON_FACTORY, credential)
          .setRootUrl("https://www-googleapis-staging.sandbox.google.com")
          .setApplicationName("Android Studio").build();
    }
    catch(IOException ex) {
      LOG.error("Error connecting to Cloud Debugger API", ex);
    }
    catch(GeneralSecurityException ex) {
      LOG.error("Error connecting to Cloud Debugger API", ex);
    }

    Window myWindow = getWindow();
    if (myWindow != null) {
      myWindow.setPreferredSize(new Dimension(545, 190));
    }
    BasicAction.saveAll();
    project.save();

    myDebugeeTarget.addActionListener(new ActionListener() {
                                        @Override
                                        public void actionPerformed(ActionEvent e) {
                                          saveFields();
                                          checkSyncStashState();
                                        }
                                      }
    );

    myElysiumProjectId.getDocument().addDocumentListener(new DocumentAdapter() {
      @Override
      protected void textChanged(DocumentEvent e) {
        refreshDebugTargetList();
      }
    });
  }

  /**
   * Refreshes the list of attachable debug targets based on the project selection.
   */
  private void refreshDebugTargetList() {
    try {
      myDebugeeTarget.removeAllItems();
      if (myElysiumProjectId.getProjectNumber() != null
          && myCloudDebuggerClient != null) {
        ListDebuggeesResponse debuggees = myCloudDebuggerClient.debuggees()
          .list().setProject(myElysiumProjectId.getProjectNumber().toString()).execute();
        if (debuggees != null &&  debuggees.getDebuggees() != null) {
          for (Debuggee debuggee : debuggees.getDebuggees()) {
            myDebugeeTarget.addItem(new DebugTarget(debuggee));
          }
        }
      }
    }
    catch (IOException ex) {
      LOG.error("Error listing debugees from Cloud Debugger API", ex);
    }
  }

  /**
   * Checks whether a stash or sync is needed based on the chosen target and local state.
   */
  private void checkSyncStashState() {
    GitRepositoryManager manager = GitUtil.getRepositoryManager(myProject);
    List<GitRepository> repositories = manager.getRepositories();
    CloudRepoSourceContext cloudRepo = null;

    if (myCloudDebuggerClient != null && !Strings.isNullOrEmpty(mySavedProjectId)) {
      ListDebuggeesResponse debuggees;
      try {
        debuggees = myCloudDebuggerClient.debuggees().list().setProject(mySavedProjectId).execute();
        for (Debuggee debuggee : debuggees.getDebuggees()) {
          if (mySavedDebugeeId.equals(debuggee.getId())) {
            for (SourceContext sourceContext : debuggee.getSourceContexts()) {
              cloudRepo = sourceContext.getCloudRepo();
              if (cloudRepo != null) {
                break;
              }
            }
          }
        }
      }
      catch (IOException ex) {
        LOG.error("Error detecting server side source context", ex);
      }
    }

    myTargetLocalRepo = null;
    if (cloudRepo != null) {
      for (GitRepository repository : repositories) {
        try {
          GitChangeUtils.resolveReference(myProject, repository.getRoot(), cloudRepo.getRevisionId());
          myTargetLocalRepo = repository;
          break;
        }
        catch(VcsException ex) {
          LOG.warn("cloud revision not found in local repo.  continuing search...");
        }
      }
    }

    Boolean needsStash = false;
    if (myTargetLocalRepo != null) {
      //check for local changes.
      try {
        if (GitUtil.hasLocalChanges(true, myProject, myTargetLocalRepo.getRoot())
            || GitUtil.hasLocalChanges(false, myProject, myTargetLocalRepo.getRoot())) {
          needsStash = true;
        }
      }
      catch (VcsException vcsException) {
        LOG.error("Error detecting local changes during attach", vcsException);
      }
    }

    if (needsStash) {
      setOKButtonText(GctBundle.getString("clouddebug.attach.anyway"));
      mySyncStashButton.setVisible(true);
      mySyncStashButton.setText(GctBundle.getString("clouddebug.stashbuttontext"));
      mySyncStashButton.putClientProperty(SYNC_TARGET, "");
      myWarningLabel2.setText(GctBundle.getString("clouddebug.shouldstash"));
      myWarningLabel.setVisible(true);
      myWarningLabel2.setVisible(true);
    }
    else {
      String syncVersion = "";

      if (!Strings.isNullOrEmpty(mySavedProjectId)
          && !Strings.isNullOrEmpty(mySavedDebugeeId)
          && myCloudDebuggerClient != null
          && myTargetLocalRepo != null
          && cloudRepo != null) {

        if (!Strings.isNullOrEmpty(myTargetLocalRepo.getCurrentRevision()) &&
            !Strings.isNullOrEmpty(cloudRepo.getRevisionId()) &&
            !myTargetLocalRepo.getCurrentRevision().equals(cloudRepo.getRevisionId())) {
          syncVersion = cloudRepo.getRevisionId();
        }
      }

      if (!Strings.isNullOrEmpty(syncVersion))
      {
        setOKButtonText(GctBundle.getString("clouddebug.attach.anyway"));
        mySyncStashButton.setText("Sync to " + syncVersion.substring(0, 7));
        mySyncStashButton.putClientProperty(SYNC_TARGET, syncVersion);
        mySyncStashButton.setVisible(true);
        myWarningLabel.setVisible(true);
        myWarningLabel2.setText(GctBundle.getString("clouddebug.sourcemismatch"));
        myWarningLabel2.setVisible(true);
      }
      else {
        setOKButtonText(GctBundle.getString("clouddebug.attach"));
        mySyncStashButton.setVisible(false);
        myWarningLabel.setVisible(false);
        myWarningLabel2.setVisible(false);
      }
    }
  }

  private void syncOrStash() {
    String targetRevision = (String)mySyncStashButton.getClientProperty(SYNC_TARGET);

    if (!Strings.isNullOrEmpty(targetRevision)) {
      //try to check out that revision.
      GitBrancher brancher = ServiceManager.getService(myProject, GitBrancher.class);
      brancher.checkout(targetRevision, Collections.singletonList(myTargetLocalRepo), new Runnable() {
        @Override
        public void run() {
          checkSyncStashState();
        }
      });
    }
    else {
      stash();
    }
  }

  private void stash() {
    if (myTargetLocalRepo == null) {
      LOG.error("unexpected null local repro in call to stash");
      return;
    }

    final ChangeListManager changeListManager = ChangeListManager.getInstance(myProject);
    if (changeListManager.isFreezedWithNotification("Can not stash changes now")) return;
    ArrayList<VirtualFile> roots = new ArrayList<VirtualFile>();
    roots.add(myTargetLocalRepo.getRoot());

    GitStashDialog d = new GitStashDialog(myProject, roots, roots.get(0));
    if (!d.showAndGet()) {
      return;
    }
    VirtualFile root = d.getGitRoot();
    final GitLineHandler h = d.handler();
    AccessToken token = DvcsUtil.workingTreeChangeStarted(myProject);
    try {
      GitHandlerUtil.doSynchronously(h, GitBundle.getString("stashing.title"), h.printableCommandLine());
    }
    finally {
      DvcsUtil.workingTreeChangeFinished(myProject, token);
    }
    ServiceManager.getService(myProject, GitPlatformFacade.class).hardRefresh(root);
    checkSyncStashState();
  }

  public String getProjectId() {
    return mySavedProjectId;
  }

  public String getDebugeeId() {
    return mySavedDebugeeId;
  }

   @Nullable
  @Override
  protected JComponent createCenterPanel() {
    return myPanel;
  }

  private void populateFields() {
    myElysiumProjectId.setText("");
  }

  private void saveFields() {
    Long number = myElysiumProjectId.getProjectNumber();
    mySavedProjectId = number != null ? number.toString() : null;
    DebugTarget selectedItem = (DebugTarget)myDebugeeTarget.getSelectedItem();
    mySavedDebugeeId = selectedItem != null ? selectedItem.getId() : null;
  }

  @Override
  protected void doOKAction() {
    if (getOKAction().isEnabled()) {
      saveFields();
      close(OK_EXIT_CODE);  // We close before kicking off the update so it doesn't interfere with the output window coming to focus.
    }
  }

  @Override
  protected ValidationInfo doValidate() {
    // These should not normally occur..
    if (!GoogleLogin.getInstance().isLoggedIn()) {
      return new ValidationInfo(GctBundle.getString("clouddebug.nologin"));
    }

    if (Strings.isNullOrEmpty(myElysiumProjectId.getText())) {
      return new ValidationInfo(GctBundle.getString("clouddebug.noprojectid"));
    }

    if (myDebugeeTarget.getSelectedItem() == null) {
      return new ValidationInfo(GctBundle.getString("clouddebug.nomodule"));
    }

    return null;
  }

  @Override
  protected JButton createJButtonForAction(Action action) {
    JButton button = super.createJButtonForAction(action);
    if (action == mySyncStashAction) {
      mySyncStashButton = button;
      mySyncStashButton.setVisible(false);
    }
    return button;
  }

  @Override
  @NotNull
  protected Action[] createActions() {
    List<Action> list = new ArrayList<Action>(Arrays.asList(super.createActions()));
    list.add(0, mySyncStashAction);
    return list.toArray(new Action[list.size()]);
  }

  private void createUIComponents() {
  }

  static class DebugTarget {
    private Debuggee myDebugee;

    public DebugTarget(Debuggee debugee) {
      myDebugee = debugee;
    }

    public String getId() {
      return myDebugee.getId();
    }

    @Override
    public String toString() {
      return myDebugee.getDescription();
    }
  }

  protected class SyncStashAction extends DialogWrapperAction {
    protected SyncStashAction() {
      super("Sync");
    }

    @Override
    protected void doAction(ActionEvent e) {
      syncOrStash();
    }
  }
}
