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

import com.google.gct.idea.util.GctBundle;
import com.intellij.execution.Executor;
import com.intellij.execution.ProgramRunnerUtil;
import com.intellij.execution.RunManager;
import com.intellij.execution.RunnerAndConfigurationSettings;
import com.intellij.execution.configurations.RunProfile;
import com.intellij.execution.executors.DefaultRunExecutor;
import com.intellij.notification.Notification;
import com.intellij.notification.NotificationGroup;
import com.intellij.notification.NotificationListener;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.ProjectManager;
import com.intellij.xdebugger.XDebugSession;
import com.intellij.xdebugger.XDebuggerManager;
import org.jetbrains.annotations.NotNull;

import javax.swing.*;
import javax.swing.event.HyperlinkEvent;
import java.util.HashSet;
import java.util.Set;
import java.util.Timer;
import java.util.TimerTask;

/**
 * CloudDebugProcessWatcher checks for updates on Cloud Debugger targets in the background.
 * When it detects a change (a new breakpoint has entered final state), it shows a notification.
 * It enumerates all open projects and their run configurations looking for cloud debug runconfigs.
 * If it finds one that is marked for watching, it attempts to update its state.
 * The watcher is not started at all unless a cloud debug runconfig is created.
 * The poll interval is currently set at 10 seconds.
 */
public class CloudDebugProcessWatcher {
  private static final int DELAY = 10000;
  private static final CloudDebugProcessWatcher ourInstance = new CloudDebugProcessWatcher();
  private volatile Timer myWatchTimer = null;

  private CloudDebugProcessWatcher() {
  }

  @NotNull
  public static CloudDebugProcessWatcher getInstance() {
    return ourInstance;
  }

  public synchronized void ensureWatcher() {
    if (myWatchTimer == null) {
      myWatchTimer = new Timer("cloud debug watcher");
      myWatchTimer.schedule(new TimerTask() {
        @Override
        public void run() {

          for (Project project : ProjectManager.getInstance().getOpenProjects()) {
            if (!project.isOpen()) {
              continue;
            }

            Set<RunProfile> debuggingProfiles = new HashSet<RunProfile>();
            XDebuggerManager debugManager = XDebuggerManager.getInstance(project);
            for(XDebugSession session : debugManager.getDebugSessions()) {
              if (!session.isStopped() && session.getRunProfile() != null) {
                debuggingProfiles.add(session.getRunProfile());
              }
            }

            RunManager manager = RunManager.getInstance(project);
            for (RunnerAndConfigurationSettings config : manager.getAllSettings()) {
              if (config.getConfiguration() == null || debuggingProfiles.contains(config.getConfiguration())) {
                continue;
              }

              if (config.getConfiguration() instanceof CloudDebugRunConfiguration) {
                final CloudDebugRunConfiguration cloudConfig = (CloudDebugRunConfiguration)config.getConfiguration();
                if (cloudConfig.isShowNotifications()) {
                  final CloudDebugProcessState state = cloudConfig.getProcessState();
                  if (state != null && state.checkForChanges(false)) {
                    final RunnerAndConfigurationSettings finalSettings = config;
                    SwingUtilities.invokeLater(new Runnable() {
                      @Override
                      public void run() {
                        NotificationGroup notificationGroup = NotificationGroup.balloonGroup("Cloud Debugger watcher");
                        String message = GctBundle.getString("clouddebug.balloonnotification.message", cloudConfig.getCloudProjectName());
                        notificationGroup.createNotification("", message, NotificationType.INFORMATION, new NotificationListener() {
                          @Override
                          public void hyperlinkUpdate(@NotNull Notification notification, @NotNull HyperlinkEvent event) {
                            notification.expire();
                            Executor executor = DefaultRunExecutor.getRunExecutorInstance();
                            ProgramRunnerUtil.executeConfiguration(cloudConfig.getProject(), finalSettings, executor);
                          }
                        }).notify(cloudConfig.getProject());
                      }
                    });
                  }
                }
              }
            }
          }
        }
      }, DELAY, DELAY);
    }
  }
}
