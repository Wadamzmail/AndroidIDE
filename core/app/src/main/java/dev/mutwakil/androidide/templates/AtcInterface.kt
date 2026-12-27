package dev.mutwakil.androidide.templates

import android.content.Context
import androidx.fragment.app.FragmentActivity
import dev.mutwakil.androidide.roomData.recentproject.RecentProject

class AtcInterface {
	interface TemplateCreationListener {
		fun onTemplateSelected(templateName: String)

		fun onCreationCancelled()

		fun onTemplateCreated(
			success: Boolean,
			message: String,
		)

		fun onTemplateCreated(
			success: Boolean,
			message: String,
			projectDir: java.io.File?,
			projectModel: RecentProject,
		) {}
	}

	fun create(
		ctx: Context,
		listener: TemplateCreationListener? = null,
	) {
		// Directly show the wizard bottom sheet (templates grid -> options)
		if (ctx is FragmentActivity) {
			val wizard = AtcWizardDialog()
			wizard.init(listener)
			wizard.show(ctx.supportFragmentManager, "atc_wizard")
		}
	}
}
