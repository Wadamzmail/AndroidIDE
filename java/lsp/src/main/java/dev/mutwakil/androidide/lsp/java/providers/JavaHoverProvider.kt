package dev.mutwakil.androidide.lsp.java.providers

import dev.mutwakil.androidide.lsp.java.compiler.CompileTask
import dev.mutwakil.androidide.lsp.java.compiler.CompilerProvider
import dev.mutwakil.androidide.lsp.java.parser.ParseTask
import dev.mutwakil.androidide.lsp.java.providers.definition.JavaDeclarations
import dev.mutwakil.androidide.lsp.java.providers.definition.KotlinDefinition
import dev.mutwakil.androidide.lsp.java.providers.definition.KotlinStubs
import dev.mutwakil.androidide.lsp.java.utils.NavigationHelper
import dev.mutwakil.androidide.lsp.java.utils.ShortTypePrinter
import dev.mutwakil.androidide.lsp.models.DocComments
import dev.mutwakil.androidide.lsp.models.Documentation
import dev.mutwakil.androidide.lsp.models.Hover
import dev.mutwakil.androidide.lsp.models.HoverParams
import dev.mutwakil.androidide.progress.ICancelChecker
import dev.mutwakil.androidide.projects.util.LibrarySource
import dev.mutwakil.androidide.projects.util.LibrarySources
import dev.mutwakil.androidide.projects.util.SourceOverloads
import jdkx.lang.model.element.Element
import jdkx.lang.model.element.ElementKind
import jdkx.lang.model.element.ExecutableElement
import jdkx.lang.model.element.PackageElement
import jdkx.lang.model.element.TypeElement
import jdkx.lang.model.element.TypeParameterElement
import jdkx.lang.model.element.VariableElement
import jdkx.lang.model.type.TypeKind
import jdkx.lang.model.type.TypeMirror
import jdkx.tools.JavaFileObject
import jdkx.tools.SimpleJavaFileObject
import openjdk.source.tree.ClassTree
import openjdk.source.tree.MethodTree
import openjdk.source.tree.Tree
import openjdk.source.tree.VariableTree
import openjdk.source.util.TreePath
import openjdk.source.util.Trees
import openjdk.tools.javac.code.Symbol
import java.io.File
import java.net.URI
import java.net.URLDecoder

/** The quick documentation of a name in a Java file. */
class JavaHoverProvider(
	private val compiler: CompilerProvider,
	cancelChecker: ICancelChecker,
	private val librarySources: (jar: File, classFile: String, name: String) -> Sequence<LibrarySource> =
		{ jar, classFile, name -> LibrarySources.instance.find(jar, classFile, name, cancelChecker::abortIfCancelled) },
) : CancelableServiceProvider(cancelChecker) {
	/** What the last request pointed at, when that is declared in Kotlin; its comment is not in the stub. */
	var kotlinDefinition: KotlinDefinition? = null
		private set

	fun hover(params: HoverParams): Hover? {
		abortIfCancelled()
		val compile = compiler.compile(params.file)
		abortIfCancelled()
		return compile.get { task ->
			val element =
				NavigationHelper.findElement(task, params.file, params.position.line + 1, params.position.column + 1, this)
			if (element == null || element.asType().kind == TypeKind.ERROR) null else hoverOf(task, element)
		}
	}

	private fun hoverOf(
		task: CompileTask,
		element: Element,
	): Hover? {
		val signature = JavaSignatures.of(element) ?: return null
		if (!NavigationHelper.isLocal(element)) {
			KotlinStubs.stubOf(element, compiler)?.let { stub ->
				kotlinDefinition = KotlinDefinition(stub, JavaDeclarations.describe(element))
			}
		}
		return Hover(signature, "java", documentationOf(task, element), containerOf(element))
	}

	private fun containerOf(element: Element): String? =
		when (val container = element.enclosingElement) {
			is TypeElement -> container.qualifiedName.toString()
			is ExecutableElement -> null
			else -> container?.toString()
		}?.ifEmpty { null }

	private fun documentationOf(
		task: CompileTask,
		element: Element,
	): Documentation {
		commentOf(element)?.let { return DocComments.parseJavadoc(it) }
		if (element.kind == ElementKind.PARAMETER) {
			return element.enclosingElement
				?.let(::commentOf)
				?.let { DocComments.describeMember(it, element.simpleName.toString(), isKDoc = false) }
				?.let { Documentation(it) }
				?: Documentation.EMPTY
		}
		if (element.kind == ElementKind.CONSTRUCTOR) {
			return element.enclosingElement?.let(::commentOf)?.let(DocComments::parseJavadoc) ?: Documentation.EMPTY
		}
		if (element is ExecutableElement) {
			overriddenBy(task, element).firstNotNullOfOrNull(::commentOf)?.let { return DocComments.parseJavadoc(it) }
		}
		return Documentation.EMPTY
	}

	/** The methods [method] overrides, the nearest supertypes' first. */
	private fun overriddenBy(
		task: CompileTask,
		method: ExecutableElement,
	): Sequence<ExecutableElement> =
		sequence {
			val owner = method.enclosingElement as? TypeElement ?: return@sequence
			val pending = ArrayDeque(task.task.types.directSupertypes(owner.asType()))
			val seen = mutableSetOf<Element>()
			while (pending.isNotEmpty()) {
				abortIfCancelled()
				val type = pending.removeFirst()
				val element = task.task.types.asElement(type) as? TypeElement ?: continue
				if (!seen.add(element)) continue
				element.enclosedElements
					.filterIsInstance<ExecutableElement>()
					.filter { it.simpleName == method.simpleName && task.task.elements.overrides(method, it, owner) }
					.forEach { yield(it) }
				pending += task.task.types.directSupertypes(type)
			}
		}

	/**
	 * The comment at [element]'s declaration, in the project's sources or in the library's; null for one
	 * that only inherits.
	 */
	private fun commentOf(element: Element): String? {
		abortIfCancelled()
		val outermost = KotlinStubs.outermostClass(element) ?: return null
		val source = compiler.findAnywhere(outermost.qualifiedName.toString())
		if (source.isPresent) return commentIn(compiler.parse(source.get()), element)
		val (jar, classFile) = binaryOf(outermost) ?: return null
		return librarySources(jar, classFile, element.simpleName.toString())
			.filterNot { it.isKotlin }
			.map { compiler.parse(LibraryFileObject(it)) }
			.firstNotNullOfOrNull { commentIn(it, element) }
	}

	private fun binaryOf(outermost: TypeElement): Pair<File, String>? {
		val uri = (outermost as? Symbol.ClassSymbol)?.classfile?.toUri()?.toString() ?: return null
		if (!uri.startsWith("jar:file:") || "!/" !in uri) return null
		val jar = URLDecoder.decode(uri.removePrefix("jar:file:").substringBefore("!/").replace("+", "%2B"), "UTF-8")
		return File(jar) to uri.substringAfter("!/")
	}

	private fun commentIn(
		parse: ParseTask,
		element: Element,
	): String? {
		val tree = declarationIn(parse, element) ?: return null
		val path = TreePath.getPath(parse.root, tree) ?: return null
		return Trees.instance(parse.task).getDocComment(path)?.takeUnless(DocComments::isInheritOnly)
	}

	private fun declarationIn(
		parse: ParseTask,
		element: Element,
	): Tree? {
		val classNames =
			generateSequence(element, Element::getEnclosingElement)
				.filterIsInstance<TypeElement>()
				.mapTo(ArrayList()) { it.simpleName.toString() }
				.asReversed()
		var members: List<Tree> = parse.root.typeDecls
		var owner: ClassTree? = null
		val classTypeParameters = mutableListOf<String>()
		for (name in classNames) {
			owner = members.filterIsInstance<ClassTree>().firstOrNull { it.simpleName.contentEquals(name) } ?: return null
			members = owner.members
			owner.typeParameters.mapTo(classTypeParameters) { it.name.toString() }
		}
		return when {
			element is TypeElement -> owner
			element is ExecutableElement -> {
				val imports = parse.root.imports.filterNot { it.isStatic }.map { it.qualifiedIdentifier.toString() }
				SourceOverloads.find(
					members.filterIsInstance<MethodTree>().filter { it.name.contentEquals(element.simpleName) },
					element.parameters.map { it.asType().toString() },
					imports,
					typeParametersOf = { method -> classTypeParameters + method.typeParameters.map { it.name.toString() } },
				) { method -> method.parameters.map { it.type.toString() } }
			}

			element.kind.isField -> members.filterIsInstance<VariableTree>().firstOrNull { it.name.contentEquals(element.simpleName) }
			else -> null
		}
	}

	private class LibraryFileObject(
		private val source: LibrarySource,
	) : SimpleJavaFileObject(URI.create("library:///${source.fileName}"), JavaFileObject.Kind.SOURCE) {
		override fun getCharContent(ignoreEncodingErrors: Boolean): CharSequence = source.text
	}
}

/** Declarations as Java would write them, without annotations and bodies. */
internal object JavaSignatures {
	/** Longer parameter lists get a line for each parameter, as Android Studio shows them. */
	private const val MAX_LINE = 48

	fun of(element: Element): String? =
		when (element) {
			is TypeElement -> type(element)
			is ExecutableElement -> if (element.kind == ElementKind.STATIC_INIT || element.kind == ElementKind.INSTANCE_INIT) null else method(element)
			is VariableElement -> variable(element)
			is TypeParameterElement -> typeParameter(element)
			is PackageElement -> "package ${element.qualifiedName}"
			else -> null
		}

	private fun type(element: TypeElement): String {
		val keyword =
			when (element.kind) {
				ElementKind.INTERFACE -> "interface"
				ElementKind.ANNOTATION_TYPE -> "@interface"
				ElementKind.ENUM -> "enum"
				ElementKind.CLASS -> "class"
				else -> element.kind.name.lowercase()
			}
		val implied =
			when (keyword) {
				"interface", "@interface" -> setOf("abstract", "static")
				"class" -> emptySet()
				else -> setOf("final", "static")
			}
		val declaration =
			(modifiers(element) - implied + keyword).joinToString(" ") + " ${element.simpleName}" + typeParameters(element.typeParameters)
		val superclass = element.superclass.takeIf { it.kind == TypeKind.DECLARED && keyword == "class" }?.let(::print)?.takeIf { it != "Object" }
		val interfaces = if (keyword == "@interface") emptyList() else element.interfaces.map(::print)
		return buildString {
			append(declaration)
			if (superclass != null) append("\nextends ").append(superclass)
			if (interfaces.isNotEmpty()) {
				append(if (keyword == "interface") "\nextends " else "\nimplements ").append(interfaces.joinToString(", "))
			}
		}
	}

	private fun method(element: ExecutableElement): String {
		val isInInterface = element.enclosingElement?.kind?.isInterface == true
		val words = modifiers(element).toMutableList()
		if (isInInterface) words -= listOf("public", "abstract")
		typeParameters(element.typeParameters).takeIf(String::isNotEmpty)?.let(words::add)
		if (element.kind == ElementKind.CONSTRUCTOR) {
			words += element.enclosingElement.simpleName.toString()
		} else {
			words += print(element.returnType)
			words += element.simpleName.toString()
		}
		val start = words.joinToString(" ")
		val parameters =
			element.parameters.mapIndexed { index, parameter ->
				val type = print(parameter.asType())
				val isVarArgs = element.isVarArgs && index == element.parameters.lastIndex
				"${if (isVarArgs) type.removeSuffix("[]") + "..." else type} ${parameter.simpleName}"
			}
		val oneLine = parameters.joinToString(", ", "$start(", ")")
		val list =
			if (parameters.isEmpty() || oneLine.length <= MAX_LINE) oneLine else parameters.joinToString(",\n", "$start(\n", "\n)") { "    $it" }
		val thrown = element.thrownTypes.map(::print)
		return if (thrown.isEmpty()) list else thrown.joinToString(", ", "$list\nthrows ")
	}

	private fun variable(element: VariableElement): String {
		if (element.kind == ElementKind.ENUM_CONSTANT) return element.simpleName.toString()
		val declaration = (modifiers(element) + print(element.asType()) + element.simpleName.toString()).joinToString(" ")
		return when (val value = element.constantValue) {
			null -> declaration
			is String -> "$declaration = \"${value.map(::escape).joinToString("")}\""
			is Char -> "$declaration = '${escape(value)}'"
			else -> "$declaration = $value"
		}
	}

	private fun escape(char: Char): String =
		when (char) {
			'\n' -> "\\n"
			'\r' -> "\\r"
			'\t' -> "\\t"
			'\b' -> "\\b"
			'\u000c' -> "\\f"
			'"', '\'', '\\' -> "\\$char"
			else -> if (char.isISOControl()) "\\u%04x".format(char.code) else char.toString()
		}

	private fun modifiers(element: Element): List<String> = element.modifiers.map { it.toString() }

	private fun typeParameters(parameters: List<TypeParameterElement>): String =
		if (parameters.isEmpty()) "" else parameters.joinToString(", ", "<", ">", transform = ::typeParameter)

	private fun typeParameter(element: TypeParameterElement): String {
		val bounds = element.bounds.map(::print).filter { it != "Object" }
		return element.simpleName.toString() + if (bounds.isEmpty()) "" else bounds.joinToString(" & ", " extends ")
	}

	private fun print(type: TypeMirror): String = ShortTypePrinter.NO_PACKAGE.print(type)
}
