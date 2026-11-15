package com.example.final_project.ui.home

import android.os.Bundle
import android.view.View
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.navigation.NavController
import androidx.navigation.fragment.NavHostFragment
import androidx.navigation.navOptions
import androidx.navigation.ui.AppBarConfiguration
import androidx.navigation.ui.NavigationUI
import androidx.navigation.ui.setupWithNavController
import com.example.final_project.MHealthApplication
import com.example.final_project.R
import com.example.final_project.data.model.UserRole
import com.example.final_project.data.repository.SupabaseUserRepository
import com.example.final_project.navigation.SessionRouter
import com.example.final_project.session.DemoSession
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.dialog.MaterialAlertDialogBuilder

class HomeActivity : AppCompatActivity() {

    private lateinit var role: UserRole
    private lateinit var navController: NavController
    private lateinit var bottomNavigation: BottomNavigationView

    private val repository: SupabaseUserRepository
        get() = (application as MHealthApplication).userRepository

    private val patientScreens = setOf(
        R.id.clinician_patient_overview,
        R.id.clinician_session,
        R.id.clinician_goals,
        R.id.clinician_feedback
    )

    private val topLevelScreens: Set<Int>
        get() = when (role) {
            UserRole.PATIENT -> setOf(
                R.id.patient_home,
                R.id.patient_progress,
                R.id.patient_feedback,
                R.id.account
            )

            UserRole.CLINICIAN -> setOf(
                R.id.clinician_patients,
                R.id.clinician_add_patient,
                R.id.account
            )
        }

    private val allowedScreens: Set<Int>
        get() = when (role) {
            UserRole.PATIENT -> topLevelScreens + setOf(
                R.id.patient_practice,
                R.id.notifications,
                R.id.data_privacy
            )

            UserRole.CLINICIAN -> topLevelScreens +
                    patientScreens + R.id.notifications
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        val user = DemoSession.user
        val sessionReady = user != null && !user.firstLogin

        // Do not restore protected fragments after the session has expired.
        super.onCreate(if (sessionReady) savedInstanceState else null)

        if (!sessionReady) {
            SessionRouter.openCurrentScreen(this)
            return
        }

        role = requireNotNull(user).role

        enableEdgeToEdge()
        setContentView(R.layout.activity_home)

        val mainView = findViewById<View>(R.id.main)

        // The outer layout handles insets once for all child screens.
        ViewCompat.setOnApplyWindowInsetsListener(mainView) { v, insets ->
            val systemBars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or
                        WindowInsetsCompat.Type.displayCutout()
            )
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())

            v.setPadding(
                systemBars.left,
                systemBars.top,
                systemBars.right,
                maxOf(systemBars.bottom, ime.bottom)
            )

            WindowInsetsCompat.CONSUMED
        }

        ViewCompat.requestApplyInsets(mainView)

        bottomNavigation = findViewById(R.id.bottom_navigation)

        bottomNavigation.inflateMenu(
            if (role == UserRole.PATIENT) {
                R.menu.patient_navigation
            } else {
                R.menu.clinician_navigation
            }
        )

        val graph = if (role == UserRole.PATIENT) {
            R.navigation.patient_navigation
        } else {
            R.navigation.clinician_navigation
        }

        // Reuse the restored host instead of resetting its graph on rotation.
        val navHost =
            supportFragmentManager.findFragmentById(R.id.role_nav_host)
                    as? NavHostFragment
                ?: NavHostFragment.create(graph).also { host ->
                    supportFragmentManager.beginTransaction()
                        .replace(R.id.role_nav_host, host)
                        .setPrimaryNavigationFragment(host)
                        .commitNow()
                }

        navController = navHost.navController

        val toolbar = findViewById<MaterialToolbar>(R.id.toolbar)

        toolbar.setupWithNavController(
            navController,
            AppBarConfiguration(topLevelScreens)
        )

        bottomNavigation.setupWithNavController(navController)

        // Keep NavigationUI's saved-tab behavior while checking account access.
        bottomNavigation.setOnItemSelectedListener { item ->
            if (canOpen(item.itemId, null)) {
                NavigationUI.onNavDestinationSelected(item, navController)
            } else {
                false
            }
        }

        // Tapping the selected tab again should not add another copy.
        bottomNavigation.setOnItemReselectedListener { }

        navController.addOnDestinationChangedListener { _, destination, args ->
            if (!canOpen(destination.id, args)) {
                mainView.post {
                    if (!isFinishing && !isDestroyed) {
                        SessionRouter.openCurrentScreen(this)
                    }
                }
            } else {
                // Secondary pages have Up navigation and no role tab bar.
                bottomNavigation.isVisible =
                    destination.id in topLevelScreens
            }
        }
    }

    // All screen links use this method rather than choosing roles themselves.
    fun open(destinationId: Int, args: Bundle? = null) {
        val user = DemoSession.user

        if (user == null || user.firstLogin || user.role != role) {
            SessionRouter.openCurrentScreen(this)
            return
        }

        if (!canOpen(destinationId, args)) {
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.navigation_unavailable)
                .setMessage(R.string.navigation_unavailable_message)
                .setPositiveButton(android.R.string.ok, null)
                .show()
            return
        }

        if (destinationId in topLevelScreens) {
            // Reuse the same destination used by the matching bottom tab.
            NavigationUI.onNavDestinationSelected(
                bottomNavigation.menu.findItem(destinationId),
                navController
            )
        } else {
            navController.navigate(
                destinationId,
                args,
                navOptions {
                    launchSingleTop = true
                }
            )
        }
    }

    // Also validate restored destinations and selected-patient arguments.
    fun canOpen(destinationId: Int, args: Bundle?): Boolean {
        val user = DemoSession.user ?: return false

        if (user.firstLogin || user.role != role) return false
        if (destinationId !in allowedScreens) return false

        if (destinationId in patientScreens) {
            val patientId = args?.getString("patientId") ?: return false

            return repository.assignedPatient(user.id, patientId) != null
        }

        return true
    }
}