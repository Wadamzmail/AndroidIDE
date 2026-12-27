/*
 *  This file is part of AndroidIDE.
 *
 *  AndroidIDE is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 *
 *  AndroidIDE is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *   along with AndroidIDE.  If not, see <https://www.gnu.org/licenses/>.
 */

package dev.mutwakil.androidide.activities

import com.termux.terminal.TerminalSession
import com.termux.app.TermuxService
import dev.mutwakil.androidide.terminal.TerminalSessionFactory
import dev.mutwakil.androidide.terminal.CommandIntentRouter
import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import android.os.IBinder
import android.util.Log
import android.view.View
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import dev.mutwakil.androidide.terminal.ComposesetupSession
import dev.mutwakil.androidide.terminal.IdeTerminalSessionClient
import dev.mutwakil.androidide.terminal.IdesetupSession
import dev.mutwakil.androidide.utils.Environment
import dev.mutwakil.androidide.utils.flashError
import com.termux.R
import com.termux.app.TermuxActivity
import com.termux.app.terminal.TermuxTerminalSessionActivityClient
import com.termux.shared.termux.shell.command.runner.terminal.TermuxSession
import org.slf4j.LoggerFactory

/**
 * @author Akash Yadav
 */
class TerminalActivity : TermuxActivity() {

  override val navigationBarColor: Int
    get() = ContextCompat.getColor(this, android.R.color.black)
  override val statusBarColor: Int
    get() = ContextCompat.getColor(this, android.R.color.black)

  // Each plugin command request that arrived before the service connected, in order.
  private val pendingCommandRequestIds = mutableListOf<String>()

  // True when this instance was started only to run a plugin's command, not recreated or reused.
  private var launchedForCommand = false

  private var canAddNewSessions = true
    set(value) {
      field = value
      findViewById<View>(R.id.new_session_button)?.isEnabled = value
    }

  companion object {

    private val log = LoggerFactory.getLogger(TerminalActivity::class.java)
    private const val KEY_TERMINAL_CAN_ADD_SESSIONS = "ide.terminal.sessions.canAddSessions"

    const val EXTRA_ONBOARDING_RUN_IDESETUP = "ide.onboarding.terminal.runIdesetup"
    const val EXTRA_ONBOARDING_RUN_IDESETUP_ARGS = "ide.onboarding.terminal.runIdesetup.args"
    
    const val EXTRA_ONBOARDING_RUN_COMPOSESETUP = "ide.onboarding.terminal.runcomposesetup"
    const val EXTRA_ONBOARDING_RUN_COMPOSESETUP_ARGS = "ide.onboarding.terminal.composesetup.args"
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    val controller = WindowCompat.getInsetsController(
      window, window.decorView)
    controller.isAppearanceLightNavigationBars = false
    controller.isAppearanceLightStatusBars = false
    // Read before super: TermuxActivity consumes the intent once its service connects.
    CommandIntentRouter.shared.requestId(intent)?.let(pendingCommandRequestIds::add)
    launchedForCommand = savedInstanceState == null && pendingCommandRequestIds.isNotEmpty()
    super.onCreate(savedInstanceState)

    canAddNewSessions = savedInstanceState?.getBoolean(
      KEY_TERMINAL_CAN_ADD_SESSIONS, true) ?: true
  }

  override fun onCreateTerminalSessionClient(): TermuxTerminalSessionActivityClient {
    return IdeTerminalSessionClient(this)
  }

  override fun onSaveInstanceState(savedInstanceState: Bundle) {
    super.onSaveInstanceState(savedInstanceState)
    savedInstanceState.putBoolean(KEY_TERMINAL_CAN_ADD_SESSIONS, canAddNewSessions)
  }

  override fun onServiceConnected(componentName: ComponentName?, service: IBinder?) {
    super.onServiceConnected(componentName, service)
    Environment.mkdirIfNotExists(Environment.TMP_DIR)

    // No service yet: keep the requests and launchedForCommand for the next connection.
    val termuxService = mTermuxService ?: return
    val requestIds = pendingCommandRequestIds.toList()
    pendingCommandRequestIds.clear()
    val closeIfNoneStarts = launchedForCommand
    launchedForCommand = false
    var unrouted = requestIds.size
    var anyStarted = false
    requestIds.forEach { requestId ->
      runCommand(termuxService, requestId) { started ->
        anyStarted = anyStarted || started
        // Withdrawn or cancelled before their sessions started: close the window opened for them.
        if (--unrouted == 0 && !anyStarted && closeIfNoneStarts) finishActivityIfNotFinishing()
      }
    }
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    val requestId = CommandIntentRouter.shared.requestId(intent) ?: return
    val service = mTermuxService
    if (service != null) runCommand(service, requestId) else pendingCommandRequestIds += requestId
  }

  /**
   * Runs a plugin's command in an idle session of that plugin, or a new one, and shows it. Tells
   * [onRouted] whether it started.
   */
  private fun runCommand(service: TermuxService, requestId: String, onRouted: (Boolean) -> Unit = {}) {
    CommandIntentRouter.shared.route(requestId, sessionFactory(service), screenClosing = { isFinishing }) { session ->
      // Destroyed meanwhile: there is no window to show it in.
      if (isDestroyed) return@route
      if (session != null) mTermuxTerminalSessionActivityClient.setCurrentSession(session)
      onRouted(session != null)
    }
  }

  private fun sessionFactory(service: TermuxService) = object : TerminalSessionFactory {
    override fun isOpen(session: TerminalSession) = service.getIndexOfSession(session) >= 0 && session.isRunning

    override fun open(name: String, bashArguments: Array<String>, workingDirectory: String?) =
      service.createTermuxSession(
        Environment.BASH_SHELL.absolutePath,
        bashArguments,
        null,
        workingDirectory,
        false,
        name
      )?.terminalSession
  }

  override fun onCreateNewSession(
    isFailsafe: Boolean,
    sessionName: String?,
    workingDirectory: String?
  ) {
    if (canAddNewSessions) {
      super.onCreateNewSession(isFailsafe, sessionName, workingDirectory)
    } else {
      flashError(R.string.msg_terminal_new_sessions_disabled)
    }
  }

  override fun setupTermuxSessionOnServiceConnected(
    intent: Intent?,
    workingDir: String?,
    sessionName: String?,
    existingSession: TermuxSession?,
    launchFailsafe: Boolean
  ) {
    // The command runs in a plugin session; a default shell beside it would be left behind.
    if (launchedForCommand && mTermuxService.isTermuxSessionsEmpty) return

    if (intent != null) {
      val runIdesetup = intent.getBooleanExtra(EXTRA_ONBOARDING_RUN_IDESETUP, false)
      val runIdesetupArgs = intent.getStringArrayExtra(EXTRA_ONBOARDING_RUN_IDESETUP_ARGS)
      if (runIdesetup && !runIdesetupArgs.isNullOrEmpty()) {
        addIdesetupSession(runIdesetupArgs)
        return
      }
      
      val runComposesetup = intent.getBooleanExtra(EXTRA_ONBOARDING_RUN_COMPOSESETUP, false)
      val runComposesetupArgs = intent.getStringArrayExtra(EXTRA_ONBOARDING_RUN_COMPOSESETUP_ARGS)
      if (runComposesetup && !runComposesetupArgs.isNullOrEmpty()) {
        addComposesetupSession(runComposesetupArgs)
        return
      }
    }

    super.setupTermuxSessionOnServiceConnected(
      intent,
      workingDir,
      sessionName,
      existingSession,
      launchFailsafe
    )
  }

  private fun addIdesetupSession(args: Array<String>) {
    val script = IdesetupSession.createScript(this) ?: run {
      log.error("Failed to add idesetup session. Cannot create script.")
      flashError(R.string.msg_cannot_create_terminal_session)
      return
    }

    Log.d("IdeSetupConfig", "buildIdeSetupArguments: ${args.joinToString(separator = " ")}")

    val session = IdesetupSession.wrap(termuxService.createTermuxSession(
      /* executablePath = */ script.absolutePath,
      /* arguments = */ args,
      /* stdin = */ null,
      /* workingDirectory = */ Environment.HOME.absolutePath,
      /* isFailSafe = */ false,
      /* sessionName = */ "IDE setup"
    ), script)

    session ?: run {
      flashError(R.string.msg_cannot_create_terminal_session)
      return
    }

    termuxTerminalSessionClient.setCurrentSession(session.terminalSession)
  }
  
  private fun addComposesetupSession(args: Array<String>) {
    val script = ComposesetupSession.createScript(this) ?: run {
      log.error("Failed to add composesetup session. Cannot create script.")
      flashError(R.string.msg_cannot_create_terminal_session)
      return
    }

    Log.d("ComposeSetupConfig", "buildComposeSetupArguments: ${args.joinToString(separator = " ")}")

    val session = ComposesetupSession.wrap(termuxService.createTermuxSession(
      /* executablePath = */ script.absolutePath,
      /* arguments = */ args,
      /* stdin = */ null,
      /* workingDirectory = */ Environment.HOME.absolutePath,
      /* isFailSafe = */ false,
      /* sessionName = */ "Compose setup"
    ), script)

    session ?: run {
      flashError(R.string.msg_cannot_create_terminal_session)
      return
    }

    termuxTerminalSessionClient.setCurrentSession(session.terminalSession)
  }
  
}