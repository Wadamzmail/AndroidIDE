@file:OptIn(KaExperimentalApi::class)

package dev.mutwakil.androidide.lsp.kotlin.hover

import org.jetbrains.kotlin.analysis.api.symbols.sourcePsiSafe
import dev.mutwakil.androidide.lsp.models.DocComments
import dev.mutwakil.androidide.lsp.models.Documentation
import dev.mutwakil.androidide.progress.ICancelChecker
import dev.mutwakil.androidide.projects.util.LibrarySource
import org.jetbrains.kotlin.analysis.api.KaExperimentalApi
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.projectStructure.KaLibraryModule
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaClassLikeSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaConstructorSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaPropertySymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaValueParameterSymbol
import org.jetbrains.kotlin.analysis.api.symbols.name
import org.jetbrains.kotlin.com.intellij.lang.java.JavaLanguage
import org.jetbrains.kotlin.com.intellij.openapi.project.Project
import org.jetbrains.kotlin.com.intellij.psi.PsiClass
import org.jetbrains.kotlin.com.intellij.psi.PsiClassOwner
import org.jetbrains.kotlin.com.intellij.psi.PsiElement
import org.jetbrains.kotlin.com.intellij.psi.PsiFileFactory
import org.jetbrains.kotlin.com.intellij.psi.PsiJavaDocumentedElement
import org.jetbrains.kotlin.com.intellij.psi.PsiMethod
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.psi.KtCallableDeclaration
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtObjectDeclaration
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.jetbrains.kotlin.psi.KtTypeAlias
import java.io.File

/** The comment of a declaration as written, and the language that says how to read it. */
internal data class RawDoc(
	val text: String,
	val isKDoc: Boolean,
) {
	fun parse(): Documentation = if (isKDoc) DocComments.parseKDoc(text) else DocComments.parseJavadoc(text)
}

/** See [dev.mutwakil.androidide.projects.util.LibrarySources.find]. */
internal typealias LibrarySourceFinder = (jar: File, classFile: String, name: String) -> Sequence<LibrarySource>

/** Finds documentation comments, in the project's sources and in those libraries come with. */
internal class DeclarationDocs(
	private val project: Project,
	private val librarySources: LibrarySourceFinder,
	private val cancelChecker: ICancelChecker,
) {
	/**
	 * What is written about [symbol]: at its declaration, else in the comment of what declares it (a
	 * parameter's function, a property's class, a constructor's class), else at what it overrides.
	 */
	fun KaSession.documentationOf(symbol: KaSymbol): Documentation {
		docAt(symbol)?.let { return it.parse() }
		val described = describedByContainer(symbol)
		if (described != null) return Documentation(described)
		if (symbol is KaConstructorSymbol) {
			return symbol.containingDeclaration?.let { docAt(it) }?.parse() ?: Documentation.EMPTY
		}
		if (symbol is KaCallableSymbol && symbol !is KaValueParameterSymbol) {
			for (overridden in symbol.allOverriddenSymbols) {
				cancelChecker.abortIfCancelled()
				docAt(overridden)?.let { return it.parse() }
			}
		}
		return Documentation.EMPTY
	}

	private fun KaSession.describedByContainer(symbol: KaSymbol): String? {
		val name = symbol.name?.asString() ?: return null
		val container =
			when (symbol) {
				is KaValueParameterSymbol -> symbol.containingDeclaration
				is KaPropertySymbol -> symbol.containingDeclaration
				else -> null
			} ?: return null
		val docs =
			listOfNotNull(
				docAt(container),
				// `@param` of a primary constructor is written at the class.
				(container as? KaConstructorSymbol)?.containingDeclaration?.let { docAt(it) },
			)
		return docs.firstNotNullOfOrNull { DocComments.describeMember(it.text, name, it.isKDoc) }
	}

	private fun KaSession.docAt(symbol: KaSymbol): RawDoc? {
		val source = symbol.sourcePsiSafe<PsiElement>()
		return if (source != null) commentOf(source) else libraryDoc(symbol)
	}

	private fun commentOf(declaration: PsiElement): RawDoc? =
		when (declaration) {
			is KtDeclaration -> declaration.docComment?.let { RawDoc(it.text, isKDoc = true) }
			is PsiJavaDocumentedElement -> declaration.docComment?.let { RawDoc(it.text, isKDoc = false) }
			else -> null
		}

	private fun KaSession.libraryDoc(symbol: KaSymbol): RawDoc? {
		val (jar, classFile) = binaryOf(symbol) ?: return null
		val name = librarySourceName(symbol) ?: return null
		return librarySources(jar, classFile, name)
			.onEach { cancelChecker.abortIfCancelled() }
			.firstNotNullOfOrNull { source -> declarationIn(source, symbol)?.let(::commentOf) }
	}

	/** The JAR and the class file [symbol] was compiled to. */
	private fun KaSession.binaryOf(symbol: KaSymbol): Pair<File, String>? {
		val path = symbol.psi?.containingFile?.virtualFile?.path
		if (path != null && "!/" in path) return File(path.substringBefore("!/")) to path.substringAfter("!/")
		// Declarations read from Kotlin metadata have no file of their own.
		val jar = (symbol.containingModule as? KaLibraryModule)?.binaryRoots?.singleOrNull() ?: return null
		val classId = classIdOf(symbol)
		val className =
			if (classId != null) {
				classId.packageFqName.asString().replace('.', '/') + "/" + classId.relativeClassName.asString().replace('.', '$')
			} else {
				(symbol as? KaCallableSymbol)?.containingJvmClassName?.replace('.', '/') ?: return null
			}
		return jar.toFile() to "$className.class"
	}

	private fun librarySourceName(symbol: KaSymbol): String? =
		if (symbol is KaConstructorSymbol) symbol.containingClassId?.shortClassName?.asString() else symbol.name?.asString()

	private fun KaSession.declarationIn(
		source: LibrarySource,
		symbol: KaSymbol,
	): PsiElement? {
		val classNames = classNamesOf(symbol)
		return if (source.isKotlin) {
			val file = KtPsiFactory(project, markGenerated = false).createFile(source.fileName, source.text)
			kotlinDeclaration(file, classNames, symbol)
		} else {
			val file = PsiFileFactory.getInstance(project).createFileFromText(source.fileName, JavaLanguage.INSTANCE, source.text)
			(file as? PsiClassOwner)?.let { javaDeclaration(it, classNames, symbol) }
		}
	}

	private fun classNamesOf(symbol: KaSymbol): List<String> =
		classIdOf(symbol)?.relativeClassName?.pathSegments()?.map { it.asString() }.orEmpty()

	private fun classIdOf(symbol: KaSymbol): ClassId? =
		when (symbol) {
			is KaClassLikeSymbol -> symbol.classId
			is KaConstructorSymbol -> symbol.containingClassId
			is KaCallableSymbol -> symbol.callableId?.classId
			else -> null
		}

	private fun kotlinDeclaration(
		file: KtFile,
		classNames: List<String>,
		symbol: KaSymbol,
	): KtDeclaration? {
		var declarations: List<KtDeclaration> = file.declarations
		var owner: KtDeclaration? = null
		for (name in classNames) {
			owner = declarations.firstOrNull { (it is KtClassOrObject || it is KtTypeAlias) && (it as KtNamedDeclaration).nameOrCompanion() == name } ?: return null
			declarations = (owner as? KtClassOrObject)?.declarations.orEmpty()
		}
		if (symbol !is KaCallableSymbol) return owner
		if (symbol is KaConstructorSymbol) {
			val declaring = owner as? KtClassOrObject ?: return null
			return (listOfNotNull(declaring.primaryConstructor) + declaring.secondaryConstructors)
				.bestOverload(symbol.parameterNames()) { constructor -> constructor.valueParameters.map { it.name } }
		}
		val name = symbol.name?.asString() ?: return null
		val inConstructor: List<KtParameter> = (owner as? KtClassOrObject)?.primaryConstructorParameters.orEmpty().filter { it.hasValOrVar() }
		return (declarations.filterIsInstance<KtCallableDeclaration>() + inConstructor)
			.filter { it.name == name && (it.receiverTypeReference != null) == (symbol.receiverParameter != null) }
			.bestOverload(symbol.parameterNames()) { callable -> callable.valueParameters.map { it.name } }
	}

	private fun KtNamedDeclaration.nameOrCompanion(): String? =
		name ?: "Companion".takeIf { (this as? KtObjectDeclaration)?.isCompanion() == true }

	private fun javaDeclaration(
		file: PsiClassOwner,
		classNames: List<String>,
		symbol: KaSymbol,
	): PsiElement? {
		var classes: Array<PsiClass> = file.classes
		var owner: PsiClass? = null
		for (name in classNames) {
			owner = classes.firstOrNull { it.name == name } ?: return null
			classes = owner.innerClasses
		}
		if (symbol !is KaCallableSymbol) return owner
		owner ?: return null
		val binary = symbol.psi
		if (binary is PsiMethod) {
			val types = binary.parameterList.parameters.map { it.type.presentableText.erased() }
			val candidates =
				owner.methods.filter { it.isConstructor == binary.isConstructor && it.name == binary.name && it.parameterList.parametersCount == types.size }
			return candidates.firstOrNull { method -> method.parameterList.parameters.map { it.type.presentableText.erased() } == types }
				?: candidates.singleOrNull()
		}
		return owner.fields.firstOrNull { it.name == symbol.name?.asString() }
	}

	private fun String.erased(): String = substringBefore('<').substringAfterLast('.').replace("...", "[]")

	private fun KaCallableSymbol.parameterNames(): List<String> =
		(this as? KaFunctionSymbol)?.valueParameters.orEmpty().map { it.name.asString() }

	private fun <T> List<T>.bestOverload(
		parameters: List<String>,
		parametersOf: (T) -> List<String?>,
	): T? = firstOrNull { parametersOf(it) == parameters } ?: singleOrNull()
}
