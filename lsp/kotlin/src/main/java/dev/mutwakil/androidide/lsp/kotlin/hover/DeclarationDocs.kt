@file:OptIn(KaExperimentalApi::class)

package dev.mutwakil.androidide.lsp.kotlin.hover

import dev.mutwakil.androidide.lsp.kotlin.utils.renderName
import dev.mutwakil.androidide.lsp.models.DocComments
import dev.mutwakil.androidide.lsp.models.Documentation
import dev.mutwakil.androidide.progress.ICancelChecker
import dev.mutwakil.androidide.projects.util.LibrarySource
import dev.mutwakil.androidide.projects.util.SourceOverloads
import java.io.File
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
import org.jetbrains.kotlin.analysis.api.symbols.sourcePsiSafe
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.analysis.api.types.KaDefinitelyNotNullType
import org.jetbrains.kotlin.analysis.api.types.KaFlexibleType
import org.jetbrains.kotlin.analysis.api.types.KaFunctionType
import org.jetbrains.kotlin.analysis.api.types.KaStarTypeProjection
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.analysis.api.types.KaTypeArgumentWithVariance
import org.jetbrains.kotlin.analysis.api.types.KaTypeParameterType
import org.jetbrains.kotlin.analysis.api.types.KaTypeProjection
import org.jetbrains.kotlin.com.intellij.lang.java.JavaLanguage
import org.jetbrains.kotlin.com.intellij.openapi.project.Project
import org.jetbrains.kotlin.com.intellij.psi.PsiClass
import org.jetbrains.kotlin.com.intellij.psi.PsiClassOwner
import org.jetbrains.kotlin.com.intellij.psi.PsiElement
import org.jetbrains.kotlin.com.intellij.psi.PsiFileFactory
import org.jetbrains.kotlin.com.intellij.psi.PsiJavaDocumentedElement
import org.jetbrains.kotlin.com.intellij.psi.PsiJavaFile
import org.jetbrains.kotlin.com.intellij.psi.PsiMethod
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.psi.KtCallableDeclaration
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtFunctionType
import org.jetbrains.kotlin.psi.KtIntersectionType
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtNullableType
import org.jetbrains.kotlin.psi.KtObjectDeclaration
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtProjectionKind
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.jetbrains.kotlin.psi.KtTypeAlias
import org.jetbrains.kotlin.psi.KtTypeElement
import org.jetbrains.kotlin.psi.KtTypeProjection
import org.jetbrains.kotlin.psi.KtTypeReference
import org.jetbrains.kotlin.psi.KtUserType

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
			is PsiJavaDocumentedElement -> declaration.docComment?.text?.takeUnless(DocComments::isInheritOnly)?.let { RawDoc(it, isKDoc = false) }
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

	private fun KaSession.kotlinDeclaration(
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
				.let { overloadOf(symbol, it) }
		}
		val name = symbol.name?.asString() ?: return null
		val inConstructor: List<KtParameter> = (owner as? KtClassOrObject)?.primaryConstructorParameters.orEmpty().filter { it.hasValOrVar() }
		return (declarations.filterIsInstance<KtCallableDeclaration>() + inConstructor)
			.filter { it.name == name }
			.let { overloadOf(symbol, it) }
	}

	/**
	 * The one of [candidates] that [symbol] was compiled from, by the receiver and the parameters. Null
	 * when there is none, or when several could be meant.
	 */
	private fun <T : KtCallableDeclaration> KaSession.overloadOf(
		symbol: KaCallableSymbol,
		candidates: List<T>,
	): T? {
		val parameters = (symbol as? KaFunctionSymbol)?.valueParameters.orEmpty()
		val names = parameters.map { it.name.asString() }
		val receiver = symbol.receiverParameter?.returnType
		val types = listOfNotNull(receiver) + parameters.map { it.returnType }

		val matching =
			candidates.filter { candidate ->
				val written = candidate.writtenTypes()
				(candidate.receiverTypeReference != null) == (receiver != null) &&
					candidate.valueParameters.map { it.name } == names &&
					types.zip(written).all { (type, reference) -> isWrittenAs(type, reference?.typeElement) }
			}
		if (matching.size <= 1) return matching.singleOrNull()
		// Such as sum() of an Iterable<Int> and of an Iterable<Long>.
		return matching.singleOrNull { candidate ->
			types.map { renderName(it).withoutSpaces() } == candidate.writtenTypes().map { it?.typeElement?.text?.withoutSpaces() }
		}
	}

	private fun KtCallableDeclaration.writtenTypes(): List<KtTypeReference?> =
		listOfNotNull(receiverTypeReference) + valueParameters.map { it.typeReference }

	/** Whether [written] can name [type]. Nullability is not compared. */
	internal fun isWrittenAs(
		type: KaType,
		written: KtTypeElement?,
	): Boolean =
		when (written) {
			is KtNullableType -> isWrittenAs(type, written.innerType)
			// `T & Any`
			is KtIntersectionType -> isWrittenAs(type, written.getLeftTypeRef()?.typeElement)
			is KtFunctionType ->
				type is KaFunctionType &&
					areWrittenAs(
						listOfNotNull(type.receiverType) + type.parameterTypes + type.returnType,
						listOfNotNull(written.receiverTypeReference) + written.parameters.map { it.typeReference } + written.returnTypeReference,
					)

			is KtUserType -> {
				val name = generateSequence(written) { it.qualifier }.mapNotNull { it.referencedName }.toList().asReversed().joinToString(".")
						.unaliasedIn(written.containingKtFile)
				namesOf(type).any { (it, arguments) -> (it == name || it.endsWith(".$name")) && hasArguments(arguments, written.typeArguments) }
			}

			else -> false
		}

	private fun areWrittenAs(
		types: List<KaType>,
		written: List<KtTypeReference?>,
	): Boolean = types.size == written.size && types.indices.all { isWrittenAs(types[it], written[it]?.typeElement) }

	private fun hasArguments(
		arguments: List<KaTypeProjection>,
		written: List<KtTypeProjection>,
	): Boolean =
		arguments.size == written.size &&
			arguments.indices.all { index ->
				when (val argument = arguments[index]) {
					is KaStarTypeProjection -> written[index].projectionKind == KtProjectionKind.STAR
					is KaTypeArgumentWithVariance -> isWrittenAs(argument.type, written[index].typeReference?.typeElement)
				}
			}

	/** What the source can call [type], with the arguments for it: its class, or the type alias it was written with. */
	private fun namesOf(type: KaType): List<Pair<String, List<KaTypeProjection>>> =
		when (type) {
			is KaTypeParameterType -> listOf(type.name.asString() to emptyList())
			is KaClassType -> listOfNotNull(type.abbreviation, type).map { it.classId.asSingleFqName().asString() to it.typeArguments }
			is KaDefinitelyNotNullType -> namesOf(type.original)
			is KaFlexibleType -> namesOf(type.lowerBound)
			else -> emptyList()
		}

	/** This name with the class that [file] imports under it, if it does. */
	private fun String.unaliasedIn(file: KtFile): String {
		val first = substringBefore('.')
		val import = file.importDirectives.firstOrNull { !it.isAllUnder && it.importedName?.asString() == first } ?: return this
		return import.importedFqName?.asString()?.plus(removePrefix(first)) ?: this
	}

	private fun String.withoutSpaces(): String = filterNot(Char::isWhitespace)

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
			val imports =
				(file as? PsiJavaFile)?.importList?.importStatements.orEmpty().filterNot { it.isOnDemand }.mapNotNull { it.qualifiedName }
			return SourceOverloads.find(
				owner.methods.filter { it.isConstructor == binary.isConstructor && it.name == binary.name },
				binary.typesOfParameters(),
				imports,
				typeParametersOf = { method ->
					(method.typeParameters.asList() + generateSequence(owner) { it.containingClass }.flatMap { it.typeParameters.asList() }).mapNotNull { it.name }
				},
			) { it.typesOfParameters() }
		}
		return owner.fields.firstOrNull { it.name == symbol.name?.asString() }
	}

	private fun PsiMethod.typesOfParameters(): List<String> = parameterList.parameters.map { it.type.canonicalText }
}
