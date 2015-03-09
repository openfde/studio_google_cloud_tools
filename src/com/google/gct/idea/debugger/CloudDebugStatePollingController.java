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

import java.util.List;
import java.util.Timer;
import java.util.TimerTask;

/**
 * The polling controller queries multiple states on a fixed interval for updates.
 */
public abstract class CloudDebugStatePollingController extends CloudDebugStateController {
  private static final int DELAY = 10000;
  private Timer myWatchTimer = null;

  protected abstract List<CloudDebugProcessState> getStates();

  public synchronized void ensurePolling() {
    if (myWatchTimer == null) {
      myWatchTimer = new Timer("cloud debug watcher");
      myWatchTimer.schedule(new TimerTask() {
        @Override
        public void run() {
          for (CloudDebugProcessState state : getStates()) {
            checkForChanges(state, false);
          }
        }
      }, DELAY, DELAY);
    }
  }
}
