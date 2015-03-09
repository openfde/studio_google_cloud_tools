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

import org.jetbrains.annotations.NotNull;

import java.util.Timer;
import java.util.TimerTask;

/**
 * Updates a single CloudDebugProcessState using hanging Gets.
 */
public class CloudDebugStateHangingGetController extends CloudDebugStateController {
  private static final int INITIAL_DELAY_MS = 2000;
  private static final int PERIOD_MS = 500;

  private CloudDebugProcessState myState;
  private Timer myListBreakpointsJob;

  public void initialize(CloudDebugProcessState state) {
    myState = state;
    checkForChanges(state, false);
  }

  public void startListening() {
    assert myState != null;
    if (myListBreakpointsJob == null) {
      myListBreakpointsJob = new Timer("list breakpoints");
      final Runnable runnable = new Runnable() {
        @Override
        public void run() {
          checkForChanges(myState, true);
          Timer timer = myListBreakpointsJob;
          if (timer != null) {
            try {
              // We run after a short period to act as a throttle.
              timer.schedule(new RunnableTimerTask(this), PERIOD_MS);
            }
            catch (IllegalStateException ex) {
              //This can happen in rare race conditions and isn't an error.  We just ignore it.
            }
          }
        }
      };
      myListBreakpointsJob.schedule(new RunnableTimerTask(runnable), INITIAL_DELAY_MS);
    }
  }

  public void stop() {
    if (myListBreakpointsJob != null) {
      myListBreakpointsJob.cancel();
    }
    myListBreakpointsJob = null;
  }

  static class RunnableTimerTask extends TimerTask {
    private final Runnable myRunnable;

    public RunnableTimerTask(@NotNull Runnable runnable) {
      myRunnable = runnable;
    }

    @Override
    public void run() {
      myRunnable.run();
    }
  }
}
