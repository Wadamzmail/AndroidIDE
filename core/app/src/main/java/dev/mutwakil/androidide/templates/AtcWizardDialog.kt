package dev.mutwakil.androidide.templates

import dev.mutwakil.androidide.templates.plugin.CgtTemplate
import android.app.Dialog
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.core.net.toUri
import androidx.core.provider.DocumentsContractCompat
import androidx.core.view.isGone
import androidx.databinding.DataBindingUtil
import androidx.fragment.app.FragmentActivity
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.transition.MaterialSharedAxis
import dev.mutwakil.androidide.R
import dev.mutwakil.androidide.activities.FolderPickerActivity
import dev.mutwakil.androidide.activities.IDEConfigurations
import dev.mutwakil.androidide.databinding.DialogAtcWizardBinding
import dev.mutwakil.androidide.project.manager.builder.LanguageType
import dev.mutwakil.androidide.templates.android.Template
import dev.mutwakil.androidide.templates.android.TemplateOptions
import dev.mutwakil.androidide.templates.android.TemplateRegistry
import dev.mutwakil.androidide.templates.android.etc.NativeCpp.Check
import dev.mutwakil.androidide.templates.preferences.Options
import dev.mutwakil.androidide.templates.preferences.WizardPreferences
import dev.mutwakil.androidide.ui.themes.IThemeManager
import dev.mutwakil.androidide.utils.Environment
import dev.mutwakil.androidide.viewmodel.MainViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.androidx.viewmodel.ext.android.activityViewModel
import java.io.File
import android.os.Environment as AndroidEnvironment

class AtcWizardDialog : BottomSheetDialogFragment() {

    private var listener: AtcInterface.TemplateCreationListener? = null
    private var selectedTemplate: Template? = null
    private var _binding: DialogAtcWizardBinding? = null

    private val viewModel by activityViewModel<MainViewModel>()
    private val binding
        get() = _binding!!

    fun init(listener: AtcInterface.TemplateCreationListener?) {
        this.listener = listener
    }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val style = IThemeManager.getInstance().getCurrentStyle(requireActivity())
        setStyle(STYLE_NORMAL, style)

        val dialog = BottomSheetDialog(requireContext(), theme)
        val ctx = requireContext()

        _binding =
            DataBindingUtil.inflate(
                LayoutInflater.from(ctx),
                R.layout.dialog_atc_wizard,
                null,
                false
            )

        setupSwitches()
        setupInputs(ctx)
        setupTemplatesGrid(ctx)
        setupButtons(ctx)

        dialog.onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    if (_binding == null) {
                        return
                    }

                    if (binding.backButton.isGone) {
                        dismiss()
                    } else {
                        showTemplatesPage()
                    }
                }
            }
        )

        dialog.setContentView(binding.root)
        return dialog
    }

    override fun onCancel(dialog: DialogInterface) {
        super.onCancel(dialog)
        viewModel.setScreen(MainViewModel.SCREEN_MAIN)
    }

    override fun onDismiss(dialog: DialogInterface) {
        super.onDismiss(dialog)
        viewModel.setScreen(MainViewModel.SCREEN_MAIN)
    }

    private fun showTemplatesPage() {
        binding.root.post {
            SheetTransitions.slide(
                binding.wizardContainer,
                binding.pageOptions,
                binding.pageTemplates,
                MaterialSharedAxis.X,
                false,
            )
            binding.backButton.visibility = View.GONE
            binding.createButton.visibility = View.GONE
        }
    }

    private fun setupSwitches() {
        with(binding) {
            useCMakeSwitch.visibility = View.GONE
            useCMakeSwitch.isChecked = Options.OPT_BUILD_SYSTEM_USE_CMAKE
            useKtsSwitch.isChecked = Options.OPT_USE_GRADLE_KTS

            useCMakeSwitch.setOnCheckedChangeListener { _, isChecked ->
                Options.OPT_BUILD_SYSTEM_USE_CMAKE = isChecked
                if (isChecked) validateAndSelectCMake()
            }

            useKtsSwitch.setOnCheckedChangeListener { _, isChecked ->
                Options.OPT_USE_GRADLE_KTS = isChecked
            }

            ndkVersionButton.visibility = View.GONE
            ndkVersionButton.setOnClickListener { showNdkVersionPicker(requireContext()) }
        }
    }

    private fun setupInputs(ctx: Context) {
        val lastSaveLocation = WizardPreferences.getLastSaveLocation(ctx)
        binding.saveLocationInput.setText(lastSaveLocation ?: Environment.PROJECTS_DIR.absolutePath)

        binding.projectNameInput.addTextChangedListener(
            SimpleTextWatcher {
                updatePackageNameFromProject(it)
                validateProjectName()
            }
        )

        binding.saveLocationInput.addTextChangedListener(SimpleTextWatcher { validateProjectName() })

        binding.saveLocationLayout.setEndIconOnClickListener {
            (activity as? FragmentActivity)?.let { act ->
                FolderPickerActivity.onFolderPicked = { uriStr ->
                    val path = SafResolver.resolveToPath(ctx, uriStr)
                    binding.saveLocationInput.setText(path)
                    WizardPreferences.setLastSaveLocation(ctx, path)
                }
                act.startActivity(Intent(act, FolderPickerActivity::class.java))
            }
        }

        setupDropdowns(ctx)
    }

    private fun setupDropdowns(ctx: Context) {
        val languageItems = arrayOf(ctx.getString(R.string.kotlin), ctx.getString(R.string.java))
        binding.languageInput.apply {
            setSimpleItems(languageItems)
            setText(languageItems[0], false)
            setOnClickListener { showDropDown() }
        }

        val sdkValues = Sdk.values()
        val minSdkDisplay = sdkValues.map { it.displayName() }.toTypedArray()
        val defIdx = sdkValues.indexOfFirst { it.api == 23 }.coerceAtLeast(0)
        Options.OPT_MIN_SDK = sdkValues.getOrNull(defIdx)?.api ?: 23
        binding.minSdkInput.apply {
            setSimpleItems(minSdkDisplay)
            setText(minSdkDisplay[defIdx], false)
            setOnClickListener { showDropDown() }
            setOnItemClickListener { _, _, position, _ ->
                Options.OPT_MIN_SDK = sdkValues.getOrNull(position)?.api ?: 23
            }
        }

        val nativeLangValues = arrayOf("C++", "C")
        binding.nativeLanguageInput.apply {
            setSimpleItems(nativeLangValues)
            setText(nativeLangValues[0], false)
            setOnClickListener { showDropDown() }
            setOnItemClickListener { _, _, position, _ ->
                Options.OPT_NATIVE_LANGUAGE = if (position == 1) "c" else "cpp"
            }
        }
    }

    private fun setupTemplatesGrid(ctx: Context) {
        val templates = TemplateRegistry.getAllTemplates()
        binding.templatesGrid.layoutManager = GridLayoutManager(ctx, 2)
        binding.templatesGrid.adapter =
            TemplateAdapter(ctx, templates) { template ->
                selectedTemplate = template
                template.configureOptions()

                if (template.javaClass.simpleName == "NativeCpp") {
                    validateNativeTemplate(ctx)
                } else {
                    proceedToOptionsPage(ctx)
                }
            }
    }

    private fun setupButtons(ctx: Context) {
        binding.backButton.setOnClickListener {
            showTemplatesPage()
        }

        binding.createButton.setOnClickListener { createProject(ctx) }
    }

    private fun validateAndSelectCMake() {
        val cmakeVersions = Check.getAllCMakeVersions()
        if (cmakeVersions.isEmpty()) {
            showAlert(
                "CMake Not Found",
                "No CMake installation found. Please install CMake from IDE Settings.",
            ) {
                startActivity(Intent(requireContext(), IDEConfigurations::class.java))
            }
            binding.useCMakeSwitch.isChecked = false
        } else {
            showCMakeVersionPicker(requireContext(), cmakeVersions)
        }
    }

    private fun validateNativeTemplate(ctx: Context) {
        val progressDialog =
            showProgress("Checking NDK...", "Please wait while we validate your NDK installation.")

        CoroutineScope(Dispatchers.IO).launch {
            val hasNdk = Check.isAtLeastOneInstalled()
            val highestNdk = if (hasNdk) Check.getHighestNdkVersion() else null
            val isValid = highestNdk?.let { Check.validateNdkVersion(it) } ?: false

            withContext(Dispatchers.Main) {
                progressDialog.dismiss()

                when {
                    !hasNdk -> showNdkError(
                        ctx,
                        getString(R.string.error_ndk_not_found_or_incompatible)
                    )

                    !isValid ->
                        showNdkError(
                            ctx,
                            "The highest NDK version found ($highestNdk) is invalid or corrupted.",
                        )

                    else -> {
                        Options.OPT_SELECTED_NDK_VERSION = highestNdk
                        proceedToOptionsPage(ctx)
                    }
                }
            }
        }
    }

    private fun showNdkError(ctx: Context, message: String) {
        showAlert(getString(R.string.native_error_title), message) {
            startActivity(Intent(ctx, IDEConfigurations::class.java))
        }
    }

    private fun proceedToOptionsPage(ctx: Context) {
        binding.root.post {
            // A plugin's template names itself freely: keep only what a project name may hold.
            val cgt = selectedTemplate as? CgtTemplate
            val plainName = selectedTemplate?.displayName?.replace(Regex("[^A-Za-z0-9 _]"), "")?.trim().orEmpty()
            val templateName = cgt?.defaultAppName ?: "My${plainName.replace(" ", "")}"
            val packageSuffix = "my${plainName.replace(Regex(" +"), ".").lowercase()}"

            binding.projectNameInput.setText(templateName)
            binding.packageNameInput.setText("com.example.$packageSuffix")

            val isNative = Options.OPT_IS_NATIVE_CPP
            binding.useCMakeSwitch.visibility = if (isNative) View.VISIBLE else View.GONE
            binding.nativeLanguageInputLayout.visibility = if (isNative) View.VISIBLE else View.GONE
            binding.ndkVersionButton.visibility = if (isNative) View.VISIBLE else View.GONE
            binding.ndkVersionButton.text = "NDK: ${Options.OPT_SELECTED_NDK_VERSION ?: "Auto"}"

            SheetTransitions.slide(
                binding.wizardContainer,
                binding.pageTemplates,
                binding.pageOptions,
                MaterialSharedAxis.X,
                true,
            )
            binding.backButton.visibility = View.VISIBLE
            binding.createButton.visibility = View.VISIBLE
        }
    }

    private fun createProject(ctx: Context) {
        val proj =
            binding.projectNameInput.text?.toString()?.trim().takeUnless { it.isNullOrBlank() }
                ?: selectedTemplate?.displayName?.replace(" ", "")
                ?: "MyProject"
        val pkg =
            binding.packageNameInput.text?.toString()?.trim().takeUnless { it.isNullOrBlank() }
                ?: "com.example.${
                    selectedTemplate?.displayName?.replace(" ", ".")?.lowercase() ?: "myproject"
                }"

        var lang =
            if (binding.languageInput.text?.toString()?.lowercase()?.startsWith("java") == true)
                LanguageType.JAVA
            else LanguageType.KOTLIN

        val sdkValues = Sdk.values()
        val minSdkDisplay = sdkValues.map { it.displayName() }.toTypedArray()
        val selectedIdx =
            minSdkDisplay.indexOf(binding.minSdkInput.text?.toString()).coerceAtLeast(0)
        val sdkApi = Options.OPT_MIN_SDK ?: 21

        val savePath =
            binding.saveLocationInput.text?.toString()?.trim().takeUnless { it.isNullOrBlank() }
                ?: Environment.PROJECTS_DIR.absolutePath
        val projectDir = File(savePath, proj)

        if (projectDir.exists()) {
            showAlert(
                "Project Already Exists",
                "A project named '$proj' already exists at this location.",
            )
            return
        }

        if (
            Options.OPT_IS_NATIVE_GAME_ACTIVITY == true &&
            WizardPreferences.getLastSaveLocation(ctx) != Environment.AT_AIDEHOME_PROJECTS.toString()
        ) {
            requireAcsHomeProjectsDir()
            return
        }

        WizardPreferences.setLastSaveLocation(ctx, savePath)
        WizardPreferences.addRecentProject(ctx, projectDir.absolutePath)

        selectedTemplate?.let { t ->
            if (t.javaClass.simpleName.contains("Compose", ignoreCase = true)) {
                lang = LanguageType.KOTLIN
            }

            CoroutineScope(Dispatchers.Main).launch {
                try {
                    t.create(
                        ctx,
                        listener,
                        TemplateOptions(
                            proj,
                            pkg,
                            lang,
                            sdkApi,
                            Options.OPT_USE_GRADLE_KTS,
                            File(savePath)
                        ),
                    )
                } catch (e: Exception) {
                    listener?.onTemplateCreated(false, "Error: ${e.message}")
                }
            }
        } ?: listener?.onCreationCancelled()

        dismiss()
    }

    private fun requireAcsHomeProjectsDir() {
        showAlert(
            "Invalid Save Location",
            "Game projects must be saved in the Android Code Studio home directory to work correctly.",
            "Automatically switch",
        ) {
            binding.saveLocationInput.setText(Environment.AT_AIDEHOME_PROJECTS.toString())
            WizardPreferences.setLastSaveLocation(
                requireContext(),
                Environment.AT_AIDEHOME_PROJECTS.toString(),
            )
        }
    }

    private fun validateProjectName() {
        val projectName = binding.projectNameInput.text?.toString()?.trim().orEmpty()
        val saveLocation = binding.saveLocationInput.text?.toString()?.trim().orEmpty()

        if (projectName.isEmpty()) {
            binding.projectNameLayout.error = null
            return
        }

        val projectDir = File(saveLocation, projectName)

        when {
            projectDir.exists() -> {
                binding.projectNameLayout.error =
                    "A project with this name already exists at this location"
                binding.createButton.isEnabled = false
            }

            !projectName.matches(Regex("^[a-zA-Z][a-zA-Z0-9_]*$")) -> {
                binding.projectNameLayout.error =
                    "Project name must start with a letter and contain only letters, numbers, and underscores"
                binding.createButton.isEnabled = false
            }

            else -> {
                binding.projectNameLayout.error = null
                binding.createButton.isEnabled = true
            }
        }
    }

    private fun updatePackageNameFromProject(projectName: CharSequence?) {
        val current = binding.packageNameInput.text?.toString()?.trim().orEmpty()
        if (current.isNotEmpty() && current.contains('.')) {
            val segs = current.split('.').toMutableList()
            segs[segs.lastIndex] =
                projectName
                    ?.toString()
                    ?.trim()
                    ?.lowercase()
                    ?.replace("[^a-zA-Z0-9_]".toRegex(), "")
                    ?.ifEmpty { "app" } ?: "app"
            binding.packageNameInput.setText(segs.joinToString("."))
        }
    }

    private fun showNdkVersionPicker(ctx: Context) {
        val versions = Check.getAllNdkVersions()
        if (versions.isEmpty()) {
            showAlert("No NDK Found", "No NDK versions are installed.")
            return
        }

        val versionLabels =
            versions.map { "$it ${if (Check.validateNdkVersion(it)) "✓" else "✗"}" }.toTypedArray()
        val currentIndex = versions.indexOf(Options.OPT_SELECTED_NDK_VERSION).coerceAtLeast(0)

        MaterialAlertDialogBuilder(ctx)
            .setTitle("Select NDK Version")
            .setSingleChoiceItems(versionLabels, currentIndex) { dialog, which ->
                val selectedVersion = versions[which]
                if (Check.validateNdkVersion(selectedVersion)) {
                    Options.OPT_SELECTED_NDK_VERSION = selectedVersion
                    binding.ndkVersionButton.text = "NDK: $selectedVersion"
                    dialog.dismiss()
                } else {
                    Toast.makeText(ctx, "Invalid NDK: $selectedVersion", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showCMakeVersionPicker(ctx: Context, versions: List<String>) {
        val versionLabels =
            versions
                .map { "$it ${if (Check.validateCMakeVersion(it) != null) "✓" else "✗"}" }
                .toTypedArray()

        MaterialAlertDialogBuilder(ctx)
            .setTitle("Select CMake Version")
            .setSingleChoiceItems(versionLabels, 0) { dialog, which ->
                val selectedVersion = versions[which]
                Check.validateCMakeVersion(selectedVersion)?.let { path ->
                    Options.OPT_CMAKE_PATH = path
                    Toast.makeText(ctx, "CMake $selectedVersion selected", Toast.LENGTH_SHORT)
                        .show()
                    dialog.dismiss()
                } ?: Toast.makeText(ctx, "Invalid CMake: $selectedVersion", Toast.LENGTH_SHORT)
                    .show()
            }
            .setNegativeButton("Cancel") { _, _ -> binding.useCMakeSwitch.isChecked = false }
            .show()
    }

    private fun showAlert(
        title: String,
        message: String,
        positiveText: String = "OK",
        onPositive: (() -> Unit)? = null,
    ) {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton(positiveText) { _, _ -> onPositive?.invoke() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showProgress(title: String, message: String) =
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(title)
            .setMessage(message)
            .setCancelable(false)
            .create()
            .apply { show() }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}

class TemplateAdapter(
    private val ctx: Context,
    private val templates: List<Template>,
    private val onTemplateClick: (Template) -> Unit,
) : RecyclerView.Adapter<TemplateVH>() {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): TemplateVH {
        val displayMetrics = ctx.resources.displayMetrics
        val screenWidthDp = displayMetrics.widthPixels / displayMetrics.density
        android.util.Log.d("TemplateAdapter", "Screen Width DP: $screenWidthDp")

        val card =
            MaterialCardView(ctx).apply {
                layoutParams =
                    ViewGroup.MarginLayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    )
                        .apply { setMargins(8.dp, 8.dp, 8.dp, 8.dp) }
                radius = 20.dp.toFloat()
                isClickable = true
                isFocusable = true
                strokeWidth = 0
                elevation = 1.dp.toFloat()
            }

        val layout = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val title =
            TextView(ctx).apply {
                textSize = 14f
                setPadding(12.dp, 12.dp, 12.dp, 8.dp)
                gravity = android.view.Gravity.CENTER
            }

        val image =
            ImageView(ctx).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP

                if (screenWidthDp >= 600) {
                    android.util.Log.d("TemplateAdapter", "Using small size for large screen")
                    layoutParams = LinearLayout.LayoutParams(100.dp, 100.dp).apply {
                        gravity = android.view.Gravity.CENTER
                    }
                } else {
                    android.util.Log.d("TemplateAdapter", "Using normal size")
                    layoutParams =
                        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 160.dp)
                }
            }

        layout.addView(title)
        layout.addView(image)
        card.addView(layout)
        return TemplateVH(card, title, image)
    }

    override fun onBindViewHolder(holder: TemplateVH, position: Int) {
        val template = templates[position]
        holder.title.text = template.displayName

        val resId =
            ctx.resources.getIdentifier(
                template.javaClass.simpleName.replace(Regex("([a-z])([A-Z])"), "$1_$2").lowercase(),
                "drawable",
                ctx.packageName,
            )
        val thumbnail = (template as? CgtTemplate)?.thumbnail()
        if (thumbnail != null) {
            holder.image.setImageBitmap(thumbnail)
        } else {
            holder.image.setImageResource(if (resId != 0) resId else android.R.drawable.ic_menu_gallery)
        }
        holder.card.setOnClickListener { onTemplateClick(template) }
    }

    override fun getItemCount() = templates.size
}

class TemplateVH(val card: MaterialCardView, val title: TextView, val image: ImageView) :
    RecyclerView.ViewHolder(card)

class SimpleTextWatcher(private val afterChanged: (CharSequence?) -> Unit) :
    android.text.TextWatcher {
    override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}

    override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}

    override fun afterTextChanged(s: android.text.Editable?) = afterChanged(s)
}

private val Int.dp: Int
    get() = (this * android.content.res.Resources.getSystem().displayMetrics.density).toInt()

internal object SafResolver {
    private const val ANDROID_DOCS_AUTHORITY = "com.android.externalstorage.documents"
    private const val ANDROIDIDE_DOCS_AUTHORITY = "dev.mutwakil.androidide.documents"

    fun resolveToPath(context: Context, uriStr: String): String {
        return try {
            val uri = uriStr.toUri()
            val docUri =
                DocumentsContractCompat.buildDocumentUriUsingTree(
                    uri,
                    DocumentsContractCompat.getTreeDocumentId(uri)!!,
                ) ?: return Environment.PROJECTS_DIR.absolutePath

            val docId =
                DocumentsContractCompat.getDocumentId(docUri)
                    ?: return Environment.PROJECTS_DIR.absolutePath

            when (docUri.authority) {
                ANDROIDIDE_DOCS_AUTHORITY -> docId
                ANDROID_DOCS_AUTHORITY -> {
                    val split = docId.split(':')
                    if (split.size != 2) return Environment.PROJECTS_DIR.absolutePath

                    if (split[0] == "primary") {
                        File(
                            AndroidEnvironment.getExternalStorageDirectory(),
                            split[1]
                        ).absolutePath
                    } else {
                        "/storage/${split[0]}/${split[1]}"
                    }
                }

                else -> Environment.PROJECTS_DIR.absolutePath
            }
        } catch (e: Exception) {
            e.printStackTrace()
            Environment.PROJECTS_DIR.absolutePath
        }
    }
}