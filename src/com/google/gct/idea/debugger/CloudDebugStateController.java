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
import com.google.api.client.googleapis.json.GoogleJsonResponseException;
import com.google.api.client.http.HttpRequest;
import com.google.api.client.http.HttpRequestInitializer;
import com.google.api.client.http.HttpTransport;
import com.google.api.client.json.JsonFactory;
import com.google.api.client.json.jackson2.JacksonFactory;
import com.google.api.client.repackaged.com.google.common.base.Strings;
import com.google.api.services.debugger.Debugger;
import com.google.api.services.debugger.model.*;
import com.google.common.util.concurrent.ListenableFuture;
import com.google.common.util.concurrent.SettableFuture;
import com.google.gct.login.CredentialedUser;
import com.google.gct.login.GoogleLogin;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.util.Ref;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.util.containers.HashSet;
import com.intellij.util.xmlb.annotations.Transient;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;

import javax.swing.*;
import java.io.IOException;
import java.net.SocketTimeoutException;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A controller is responsible for keeping one or more clouddebugprocessstate objects up to date and notifies clients
 * when state changes.
 * It also performs asynchronous operations to retrieve fully hydrated breakpoints.
 */
public class CloudDebugStateController {
  public static final String ROOT_URL = "https://www.googleapis.com";
  public static final JsonFactory JSON_FACTORY = JacksonFactory.getDefaultInstance();
  public static final int CONNECTION_TIMEOUT_MS = 120 * 1000;
  private static final Logger LOG = Logger.getInstance(CloudDebugStateController.class);
  private static final Comparator<Breakpoint> BREAKPOINT_COMPARER = getComparator();

  private final ConcurrentHashMap<String, Breakpoint> myFullFinalBreakpoints = new ConcurrentHashMap<String, Breakpoint>();
  private final ConcurrentHashMap<String, Debugger> myDebuggerClients = new ConcurrentHashMap<String, Debugger>();
  private final List<CloudBreakpointListener> myBreakpointListChangedListeners = new ArrayList<CloudBreakpointListener>();

  protected CloudDebugStateController() {
  }

  private static int toIntValue(Integer integer) {
    return integer != null ? integer.intValue() : 0;
  }

  private static long toLongValue(Long longValue) {
    return longValue != null ? longValue.longValue() : 0;
  }

  private static Comparator<Breakpoint> getComparator() {
    return new Comparator<Breakpoint>() {
      private boolean isSourceLocationValid(SourceLocation sourceLocation) {
        if (sourceLocation == null) {
          return false;
        }
        if (Strings.isNullOrEmpty(sourceLocation.getPath())) {
          return false;
        }
        if (sourceLocation.getLine() == null) {
          return false;
        }
        return true;
      }

      @SuppressWarnings("ConstantConditions")
      @Override
      public int compare(Breakpoint o1, Breakpoint o2) {
        if (o2.getFinalTime() == null && o1.getFinalTime() != null) {
          return 1;
        }
        if (o2.getFinalTime() != null && o1.getFinalTime() == null) {
          return -1;
        }
        if (o2.getFinalTime() == null && o1.getFinalTime() == null) {
          //compare file and line
          SourceLocation s1 = o1.getLocation();
          SourceLocation s2 = o2.getLocation();
          boolean s1Valid = isSourceLocationValid(s1);
          boolean s2Valid = isSourceLocationValid(s2);
          if (!s1Valid && !s2Valid) {
            return 0;
          }
          if (s1Valid && !s2Valid) {
            return -1;
          }
          if (!s1Valid && s2Valid) {
            return 1;
          }
          if (s1.getPath().equals(s2.getPath())) {
            long s1Line = toLongValue(s1.getLine().longValue());
            long s2Line = toLongValue(s2.getLine().longValue());
            if (s1Line > s2Line) {
              return 1;
            }
            if (s1Line < s2Line) {
              return -1;
            }
            return 0;
          }
          return s1.getPath().compareTo(s2.getPath());
        }
        long s1Seconds = toLongValue(o1.getFinalTime().getSeconds());
        long s2Seconds = toLongValue(o2.getFinalTime().getSeconds());
        if (s1Seconds == s2Seconds) {
          int s1Nanos = toIntValue(o1.getFinalTime().getNanos());
          int s2Nanos = toIntValue(o2.getFinalTime().getNanos());
          if (s1Nanos == s2Nanos) {
            return 0;
          }
          return s1Nanos < s2Nanos ? 1 : -1;
        }
        return s1Seconds < s2Seconds ? 1 : -1;
      }
    };
  }

  /**
   * Called from the {@link com.google.gct.idea.debugger.CloudBreakpointHandler} to remove breakpoints from the server.
   *
   * @param breakpointId
   */
  void deleteBreakpoint(@NotNull CloudDebugProcessState state, @NotNull String breakpointId) {
    final Debugger client = getCloudDebuggerClient(state);
    if (client == null) {
      LOG.error("no client available attempting to setBreakpoint");
      return;
    }
    try {
      client.debuggees().breakpoints().delete(state.getDebuggeeId(), breakpointId).execute();
    }
    catch (IOException ex) {
      LOG.warn("exception deleting breakpoint " + breakpointId, ex);
    }
  }

  /**
   * Called from the CloudDebugProcessHandler to set a breakpoint.
   *
   * @param serverBreakpoint
   * @param errorHandler
   * @return
   */
  String setBreakpoint(@NotNull CloudDebugProcessState state,
                       @NotNull Breakpoint serverBreakpoint,
                       @Nullable BreakpointErrorHandler errorHandler) {
    final Debugger client = getCloudDebuggerClient(state);
    if (client == null) {
      LOG.error("no client available attempting to setBreakpoint");
      return null;
    }

    try {
      // Delete old breakpoints at this location.
      List<Breakpoint> currentList = state.getCurrentServerBreakpointList();
      SourceLocation location = serverBreakpoint.getLocation();
      for (Breakpoint serverBp : currentList) {
        if (serverBp.getIsFinalState() != Boolean.TRUE &&
            serverBp.getLocation().getLine() != null &&
            serverBp.getLocation().getLine().equals(location.getLine()) &&
            !Strings.isNullOrEmpty(serverBp.getLocation().getPath()) &&
            serverBp.getLocation().getPath().equals(location.getPath())) {
          deleteBreakpoint(state, serverBp.getId());
        }
      }

      SetBreakpointResponse addResponse = client.debuggees().breakpoints().set(state.getDebuggeeId(), serverBreakpoint).execute();

      if (addResponse != null && addResponse.getBreakpoint() != null) {
        Breakpoint result = addResponse.getBreakpoint();
        if (result.getStatus() != null && result.getStatus().getIsError() == Boolean.TRUE && errorHandler != null &&
            result.getStatus().getDescription() != null) {
          errorHandler.handleError(BreakpointUtil.getUserErrorMessage(result.getStatus()));
        }
        return addResponse.getBreakpoint().getId();
      }
    }
    catch (IOException ex) {
      LOG.error("exception setting a breakpoint", ex);
    }

    return null;
  }

  public void addListener(@NotNull CloudBreakpointListener listener) {
    myBreakpointListChangedListeners.add(listener);
  }

  public void removeListener(@NotNull CloudBreakpointListener listener) {
    myBreakpointListChangedListeners.remove(listener);
  }

  /**
   * checkForChanges does a synchronous query to the server and compares the result to see if there are changes from the current state.
   * This is normally called from a background thread.
   */
  @Transient
  protected void checkForChanges(@NotNull CloudDebugProcessState state, boolean blockingCall) {
    checkForChanges(state, blockingCall, true);
  }

  /**
   * checkForChanges does a synchronous query to the server and compares the result to see if there are changes from the current state.
   * it returns true if a change is detected.
   * This is normally called from a background thread.
   *
   * @param waitForChanges   If true, the method will hang until a timeout or a change occurs on the server.
   * @param retryIfDataReady If true, the method will re-query one time if the server returns 409 (data ready).
   */
  @Transient
  private void checkForChanges(@NotNull final CloudDebugProcessState state, boolean waitForChanges, boolean retryIfDataReady) {
    final Debugger client = getCloudDebuggerClient(state);
    if (client == null) {
      LOG.error("no client available attempting to checkForChanges");
      return;
    }

    boolean changed;
    String tokenToSend = state.getWaitToken();
    if (!waitForChanges) {
      tokenToSend = null;  //Reset the token so we don't wait.
    }

    List<Breakpoint> currentList;
    try {
      ListBreakpointsResponse response =
        client.debuggees().breakpoints().list(state.getDebuggeeId()).setIncludeInactive(Boolean.TRUE).setAction("CAPTURE")
          .setStripResults(Boolean.TRUE).setWaitToken(tokenToSend).execute();
      currentList = response.getBreakpoints();
      String responseWaitToken = response.getWaitToken();
      if (waitForChanges) {
        changed = true;
      }
      else {
        if (!Strings.isNullOrEmpty(responseWaitToken)) {
          changed = state.getWaitToken() == null || !responseWaitToken.equals(state.getWaitToken());
        }
        else {
          changed = state.getWaitToken() != null;
        }
      }
      state.setWaitToken(responseWaitToken);
    }
    catch (SocketTimeoutException ex) {
      // Timeout is expected on a hanging get.
      return;
    }
    catch (GoogleJsonResponseException ex) {
      // A 409 JsonResponseException is used by the server to indicate to us a change happened and
      // we need to requery.
      if (ex.getDetails().getCode() == 409) {
        if (retryIfDataReady) {
          checkForChanges(state, waitForChanges, false);
          return;
        }
        return;
      }
      LOG.warn("exception listing breakpoints", ex);
      return;
    }
    catch (IOException ex) {
      LOG.warn("exception listing breakpoints", ex);
      return;
    }

    if (currentList != null) {
      Collections.sort(currentList, BREAKPOINT_COMPARER);
    }

    if (changed) {
      //Clear out the obsolete breakpoint cache for old items.
      HashSet<String> toRemoveSet = new HashSet<String>();
      toRemoveSet.addAll(myFullFinalBreakpoints.keySet());
      if (!toRemoveSet.isEmpty() && currentList != null) {
        for (Breakpoint bp : currentList) {
          toRemoveSet.remove(bp.getId());
        }
      }

      for (String idToRemove : toRemoveSet) {
        myFullFinalBreakpoints.remove(idToRemove);
      }
    }

    state.setCurrentServerBreakpointList(
      currentList != null ? ContainerUtil.immutableList(currentList) : ContainerUtil.immutableList(new ArrayList<Breakpoint>()));

    if (changed) {
      fireBreakpointsChanged(state);
    }
  }

  public void fireBreakpointsChanged(@NotNull CloudDebugProcessState state) {
    for (CloudBreakpointListener listener : myBreakpointListChangedListeners) {
      listener.onBreakpointListChanged(state);
    }
  }

  /**
   * Returns a fully realized breakpoint with all results possibly asynchronously
   *
   * @param id
   * @return
   */
  @Nullable
  public ListenableFuture<Breakpoint> resolveBreakpointAsync(final @NotNull CloudDebugProcessState state, @NotNull final String id) {
    final Debugger client = getCloudDebuggerClient(state);
    if (client == null) {
      LOG.error("no client available attempting to resolveBreakpointAsync");
      return null;
    }
    List<Breakpoint> currentList = state.getCurrentServerBreakpointList();
    final SettableFuture<Breakpoint> future = SettableFuture.create();
    final Ref<Breakpoint> resultingBreakpointRef = new Ref<Breakpoint>();
    for (Breakpoint serverBreakpointCandidate : currentList) {
      if (serverBreakpointCandidate.getId().equals(id)) {
        resultingBreakpointRef.set(serverBreakpointCandidate);
        break;
      }
    }

    if (!resultingBreakpointRef.isNull()) {
      if (resultingBreakpointRef.get().getIsFinalState() != Boolean.TRUE) {
        future.set(resultingBreakpointRef.get());
        return future;
      }

      ApplicationManager.getApplication().executeOnPooledThread(new Runnable() {
        @Override
        public void run() {
          //At this point, the user has selected a final state breakpoint which is not yet hydrated.
          //So we query the server to get this final on a worker thread and then run the runnable back on ui
          GetBreakpointResponse response;
          try {
            response = client.debuggees().breakpoints().get(state.getDebuggeeId(), id).execute();
            Breakpoint result = response.getBreakpoint();
            if (result != null) {
              resultingBreakpointRef.set(result);
              myFullFinalBreakpoints.put(id, result);
              SwingUtilities.invokeLater(new Runnable() {

                @Override
                public void run() {
                  future.set(resultingBreakpointRef.get());
                }
              });
            }
          }
          catch (IOException e) {
            LOG.error("IOException hydrating a final snapshot ", e);
            future.setException(e);
          }
        }
      });
      return future;
    }
    LOG.warn("could not resolve breakpoint " + id);

    return null;
  }

  @TestOnly
  void setClient(@NotNull String userEmail, @NotNull Debugger mockClient) {
    myDebuggerClients.put(userEmail, mockClient);
  }

  @Nullable
  protected Debugger getCloudDebuggerClient(final @NotNull CloudDebugProcessState state) {
    if (Strings.isNullOrEmpty(state.getUserEmail())) {
      LOG.error("unexpected null email in controller initialize.");
      return null;
    }
    Debugger cloudDebuggerClient = myDebuggerClients.get(state.getUserEmail());

    if (cloudDebuggerClient == null) {
      try {
        CredentialedUser user = GoogleLogin.getInstance().getAllUsers().get(state.getUserEmail());
        final Credential credential = (user != null ? user.getCredential() : null);
        if (credential != null) {
          HttpRequestInitializer initializer = new HttpRequestInitializer() {
            @Override
            public void initialize(HttpRequest httpRequest) throws IOException {
              httpRequest.setConnectTimeout(CONNECTION_TIMEOUT_MS);
              httpRequest.setReadTimeout(CONNECTION_TIMEOUT_MS);
              credential.initialize(httpRequest);
            }
          };

          HttpTransport httpTransport = GoogleNetHttpTransport.newTrustedTransport();
          cloudDebuggerClient =
            new Debugger.Builder(httpTransport, JSON_FACTORY, initializer).setRootUrl(ROOT_URL).setApplicationName("Android Studio")
              .build();
        }
      }
      catch (IOException ex) {
        LOG.warn("Error connecting to Cloud Debugger API", ex);
      }
      catch (GeneralSecurityException ex) {
        LOG.warn("Error connecting to Cloud Debugger API", ex);
      }

      if (cloudDebuggerClient != null) {
        myDebuggerClients.put(state.getUserEmail(), cloudDebuggerClient);
      }
    }
    return cloudDebuggerClient;
  }

  public static interface CloudBreakpointListener {
    void onBreakpointListChanged(CloudDebugProcessState state);
  }

  public static interface BreakpointErrorHandler {
    void handleError(String errorMessage);
  }
}
