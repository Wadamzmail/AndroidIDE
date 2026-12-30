; The first pattern that matches a node colors it: one that starts further out, then one that is
; higher in this file. A pattern that goes on after the node it colors matches later than one that
; does not, so nothing here matches every identifier: those that no pattern colors are plain text.
; The app leaves out the last word of a list for #any-of?, so each list here ends with an empty one.
;
; Color schemes may have a style for the start of a name only: "function.invocation" is the style of
; "function.invocation.extension" where that has none.

;;; Declarations. Those in locals.scm have the same shape there, which gives their uses this color.

(function_declaration
	(simple_identifier) @function.declaration)

(type_parameter
	(type_identifier) @type.parameter)
(type_constraint
	(type_identifier) @type.parameter)

(enum_entry
	(simple_identifier) @constant.enum)

(source_file
	(property_declaration
		(variable_declaration
			(simple_identifier) @property.top_level)))
(class_body
	(property_declaration
		(variable_declaration
			(simple_identifier) @property.class)))
(enum_class_body
	(property_declaration
		(variable_declaration
			(simple_identifier) @property.class)))
(statements
	(property_declaration
		(variable_declaration
			(simple_identifier) @property.local)))
(property_declaration
	(multi_variable_declaration
		(variable_declaration
			(simple_identifier) @property.local)))

(class_parameter
	(binding_pattern_kind)
	. (simple_identifier) @property.class)
(class_parameter
	. (simple_identifier) @parameter)
(class_parameter
	(modifiers)
	. (simple_identifier) @parameter)

(parameter
	(simple_identifier) @parameter)
(parameter_with_optional_type
	(simple_identifier) @parameter)
(lambda_parameters
	(variable_declaration
		(simple_identifier) @parameter))
(lambda_parameters
	(multi_variable_declaration
		(variable_declaration
			(simple_identifier) @parameter)))

;;; Packages

(package_header
	(identifier
		(simple_identifier) @namespace))
(import_header
	(identifier
		(simple_identifier) @namespace))

;;; Annotations

(annotation "@" @attribute)
(use_site_target) @attribute
(annotation
	(user_type
		(type_identifier) @attribute))
(annotation
	(constructor_invocation
		(user_type
			(type_identifier) @attribute)))

(file_annotation "@" @attribute)
(file_annotation "file" @attribute)
(file_annotation ":" @attribute)
(file_annotation
	(user_type
		(type_identifier) @attribute))
(file_annotation
	(constructor_invocation
		(user_type
			(type_identifier) @attribute)))

;;; What is left of a declaration in code that the grammar does not know

(ERROR
	"fun"
	. (simple_identifier) @function.declaration)

;;; Calls

(constructor_invocation
	(user_type
		(type_identifier) @constructor))

(value_argument
	. (simple_identifier) @parameter.named
	. "=")

; What a statement calls by a name in upper case is likely a composable: a new object would be unused
(statements
	(call_expression
		. (simple_identifier) @function.invocation.composable
		(#match? @function.invocation.composable "^[A-Z]")))
(statements
	(call_expression
		. (call_expression ; Column(...) { }
			. (simple_identifier) @function.invocation.composable)
		(#match? @function.invocation.composable "^[A-Z]")))

(call_expression
	. (simple_identifier) @function.invocation.constructor
	(#match? @function.invocation.constructor "^[A-Z][A-Za-z0-9]*[a-z]"))

; Functions of the standard library that are in no class
(call_expression
	. (simple_identifier) @function.invocation.package
	(#any-of? @function.invocation.package
		"TODO" "arrayListOf" "arrayOf" "arrayOfNulls" "assert" "booleanArrayOf" "buildList" "buildMap"
		"buildSet" "buildString" "byteArrayOf" "charArrayOf" "check" "checkNotNull" "compareBy"
		"compareByDescending" "compareValues" "compareValuesBy" "contextOf" "doubleArrayOf" "emptyArray"
		"emptyList" "emptyMap" "emptySequence" "emptySet" "enumEntries" "enumValueOf" "enumValues" "error"
		"floatArrayOf" "generateSequence" "hashMapOf" "hashSetOf" "intArrayOf" "iterator" "lazy" "lazyOf"
		"linkedMapOf" "linkedSetOf" "listOf" "listOfNotNull" "longArrayOf" "mapOf" "maxOf" "measureTime"
		"measureTimeMillis" "minOf" "mutableListOf" "mutableMapOf" "mutableSetOf" "print" "println"
		"readLine" "readln" "readlnOrNull" "repeat" "require" "requireNotNull" "run" "runCatching"
		"sequence" "sequenceOf" "setOf" "setOfNotNull" "shortArrayOf" "sortedMapOf" "sortedSetOf"
		"suspendCoroutine" "synchronized" "thread" "typeOf" "ubyteArrayOf" "uintArrayOf" "ulongArrayOf"
		"ushortArrayOf" "with"
		; kotlinx.coroutines and Compose
		"async" "awaitAll" "callbackFlow" "channelFlow" "coroutineScope" "delay" "derivedStateOf" "flow"
		"flowOf" "launch" "mutableIntStateOf" "mutableStateListOf" "mutableStateMapOf" "mutableStateOf"
		"runBlocking" "snapshotFlow" "supervisorScope" "withContext" "withTimeout" "withTimeoutOrNull" "yield" ""))

; Composables that return a value
(call_expression
	. (simple_identifier) @function.invocation.composable
	(#match? @function.invocation.composable "^(remember([A-Z][A-Za-z0-9]*)?|animate[A-Z][A-Za-z0-9]*AsState|(string|painter|color|dimension|plural[sS]tring|integer|boolean)(Array)?Resource|produceState|hiltViewModel|viewModel|isSystemInDarkTheme)$"))

(call_expression
	. (simple_identifier) @function.invocation)

; Extension functions of the standard library
(call_expression
	(navigation_expression
		(navigation_suffix
			(simple_identifier) @function.invocation.extension) .)
	(#any-of? @function.invocation.extension
		"all" "also" "any" "appendLine" "apply" "asFlow" "asList" "asReversed" "asSequence" "asStateFlow"
		"asSharedFlow" "associate" "associateBy" "associateWith" "average" "bufferedReader" "bufferedWriter"
		"capitalize" "chunked" "coerceAtLeast" "coerceAtMost" "coerceIn" "collectAsState" "collectAsStateWithLifecycle"
		"collectLatest" "commonPrefixWith" "contentEquals" "contentToString" "copyRecursively" "copyTo" "count"
		"debounce" "decapitalize" "deleteRecursively" "distinct" "distinctBy" "distinctUntilChanged" "drop"
		"dropLast" "dropLastWhile" "dropWhile" "elementAt" "elementAtOrElse" "elementAtOrNull" "endsWith" "filter"
		"filterIndexed" "filterIsInstance" "filterKeys" "filterNot" "filterNotNull" "filterTo" "filterValues" "find"
		"findLast" "first" "firstNotNullOf" "firstNotNullOfOrNull" "firstOrNull" "flatMap" "flatMapLatest" "flatMapTo"
		"flatten" "flowOn" "fold" "foldIndexed" "forEach" "forEachIndexed" "forEachLine" "format" "fromHtml"
		"getOrDefault" "getOrElse" "getOrNull" "getOrPut" "getOrThrow" "getValue" "groupBy" "groupingBy"
		"ifBlank" "ifEmpty" "indexOfFirst" "indexOfLast" "intersect" "isBlank" "isDigit" "isLetter"
		"isLetterOrDigit" "isLowerCase" "isNotBlank" "isNotEmpty" "isNullOrBlank" "isNullOrEmpty" "isUpperCase"
		"isWhitespace" "joinToString" "last" "lastOrNull" "launchIn" "let" "lineSequence" "lines" "lowercase"
		"map" "mapCatching" "mapIndexed" "mapIndexedNotNull" "mapKeys" "mapLatest" "mapNotNull" "mapNotNullTo" "mapTo"
		"mapValues" "matches" "max" "maxBy" "maxByOrNull" "maxOf" "maxOfOrNull" "maxOrNull" "min" "minBy" "minByOrNull"
		"minOf" "minOfOrNull" "minOrNull" "none" "onCompletion" "onEach" "onFailure" "onStart" "onSuccess" "orEmpty"
		"padEnd" "padStart" "partition" "plus" "minus" "prependIndent" "random" "readBytes" "readLines" "readText"
		"receiveAsFlow" "recover" "reduce" "removePrefix" "removeSuffix" "removeSurrounding" "replaceAfter" "replaceBefore"
		"replaceFirst" "replaceFirstChar" "replaceIndent" "resolve" "reversed" "reversedArray" "run" "runCatching"
		"shuffled" "single" "singleOrNull" "sliceArray" "slice" "sortBy" "sortByDescending" "sortDescending" "sortWith"
		"sorted" "sortedArray" "sortedBy" "sortedByDescending" "sortedDescending" "sortedWith" "split" "splitToSequence"
		"stateIn" "subtract" "sum" "sumBy" "sumOf" "substringAfter" "substringAfterLast" "substringBefore"
		"substringBeforeLast" "take" "takeIf" "takeLast" "takeLastWhile" "takeUnless" "takeWhile" "toArray" "toBoolean"
		"toBooleanArray" "toByteArray" "toCharArray" "toDoubleArray" "toDoubleOrNull" "toFloatArray" "toFloatOrNull"
		"toHashSet" "toIntArray" "toIntOrNull" "toList" "toLongArray" "toLongOrNull" "toMap" "toMutableList" "toMutableMap"
		"toMutableSet" "toPair" "toPath" "toRegex" "toSet" "toSortedMap" "toSortedSet" "toTypedArray" "toUri" "trim" "trimEnd"
		"trimIndent" "trimMargin" "trimStart" "union" "unzip" "uppercase" "use" "useLines" "walk" "walkBottomUp"
		"walkTopDown" "windowed" "withIndex" "writeBytes" "writeText" "zip" "zipWithNext"
		; Modifiers of Compose
		"align" "alpha" "animateContentSize" "aspectRatio" "background" "border" "clickable" "clip" "combinedClickable"
		"defaultMinSize" "drawBehind" "fillMaxHeight" "fillMaxSize" "fillMaxWidth" "focusRequester" "graphicsLayer"
		"height" "heightIn" "horizontalScroll" "imePadding" "matchParentSize" "navigationBarsPadding" "offset"
		"onGloballyPositioned" "padding" "pointerInput" "requiredSize" "rotate" "scale" "shadow" "size" "sizeIn"
		"statusBarsPadding" "systemBarsPadding" "testTag" "verticalScroll" "weight" "width" "widthIn" "wrapContentHeight"
		"wrapContentSize" "wrapContentWidth" "zIndex" ""))

(call_expression
	(navigation_expression
		(navigation_suffix
			(simple_identifier) @function.invocation.member) .))

(infix_expression
	(_)
	. (simple_identifier) @function.invocation.extension
	. (_)
	(#not-match? @function.invocation.extension "^(abstract|annotation|as|break|by|catch|class|companion|const|constructor|continue|crossinline|do|else|enum|final|finally|for|fun|if|import|in|infix|init|inline|inner|interface|internal|is|lateinit|noinline|object|override|package|private|protected|public|reified|return|sealed|suspend|tailrec|throw|try|typealias|val|var|vararg|when|where|while)$"))

(callable_reference
	"::"
	(simple_identifier) @function.invocation.member)

;;; Members

; R.string.app_name: the class, then the field. #eq? never matches a word here, so this is #match?.
(navigation_expression
	(simple_identifier) @type @_resources
	(navigation_suffix
		(simple_identifier) @type)
	(#match? @_resources "^R$"))
(navigation_expression
	(navigation_expression
		(simple_identifier) @type @_resources
		(navigation_suffix))
	(navigation_suffix
		(simple_identifier) @constant)
	(#match? @_resources "^R$"))

(navigation_suffix
	(simple_identifier) @constant
	(#match? @constant "^[A-Z][A-Z0-9_]+$"))

(navigation_suffix
	(simple_identifier) @property.class.extension
	(#any-of? @property.class.extension
		"dp" "em" "extension" "indices" "javaClass" "lastIndex" "lifecycleScope" "nameWithoutExtension" "sp" "viewModelScope" ""))

(navigation_suffix
	(simple_identifier) @property.class)

;;; Labels, before keywords, for the names after "this@" and "super@"

(label) @label
(this_expression
	(type_identifier) @label)
(super_expression
	"super@"
	(type_identifier) @label)

;;; Comments

((multiline_comment) @comment.documentation
	(#match? @comment.documentation "^/[*][*][^/]"))

[
	(line_comment)
	(multiline_comment)
] @comment

(shebang_line) @preproc

;;; Literals

; The parts of a string have a color each, and its quotes that of the string. A backslash escapes
; nothing in a raw string.
(string_literal) @string.container
((string_literal
	(string_content) @string.raw) @_raw
	(#match? @_raw "^[$]*\"\"\""))
(string_content) @string
; Code in a string that no other pattern colors is plain, not like the string: no scheme has this style
(interpolated_identifier) @interpolation.container
(interpolated_expression) @interpolation.container
[
	(interpolation_identifier_start)
	(interpolation_expression_start)
	(interpolation_expression_end)
] @string.escape

(character_literal) @string.container
(character_escape_seq) @string.escape

[
	(integer_literal)
	(long_literal)
	(hex_literal)
	(bin_literal)
	(unsigned_literal)
	(real_literal)
] @number

[
	(null_literal)
	(boolean_literal)
] @constant.builtin

;;; Keywords

[
	(class_modifier)
	(member_modifier)
	(function_modifier)
	(property_modifier)
	(platform_modifier)
	(variance_modifier)
	(parameter_modifier)
	(visibility_modifier)
	(reification_modifier)
	(inheritance_modifier)
] @type.qualifier

[
	"this"
	"this@"
	"super"
	"super@"
] @variable.builtin

[
	"as"
	"as?"
	"break"
	"break@"
	"by"
	"catch"
	"class"
	"companion"
	"constructor"
	"context"
	"continue"
	"continue@"
	"do"
	"dynamic"
	"else"
	"enum"
	"field"
	"finally"
	"for"
	"fun"
	"get"
	"if"
	"import"
	"in"
	"init"
	"interface"
	"is"
	"object"
	"package"
	"return"
	"return@"
	"set"
	"suspend"
	"throw"
	"try"
	"typealias"
	"val"
	"var"
	"when"
	"where"
	"while"
] @keyword

; "!is" and "!in"
(check_expression "!" @keyword)
(range_test "!" @keyword)
(type_test "!" @keyword)

;;; Operators and punctuation

(lambda_literal ["{" "}" "->"] @bracket.lambda)

(quest) @operator

[
	"!"
	"!!"
	"!="
	"!=="
	"%"
	"%="
	"&"
	"&&"
	"*"
	"*="
	"+"
	"++"
	"+="
	","
	"-"
	"--"
	"-="
	"->"
	"."
	".."
	"..<"
	"/"
	"/="
	":"
	"::"
	";"
	"<"
	"<="
	"="
	"=="
	"==="
	">"
	">="
	"?."
	"?:"
	"||"
] @operator

[
	"("
	")"
	"["
	"]"
	"{"
	"}"
] @bracket

;;; Names

; Code that the grammar does not know has keywords parsed as names. The soft ones that are common as
; names, like "data" and "value", are not here.
((simple_identifier) @keyword
	(#any-of? @keyword
		"abstract" "annotation" "as" "break" "by" "catch" "class" "companion" "const" "constructor"
		"continue" "crossinline" "do" "else" "enum" "final" "finally" "for" "fun" "if" "import" "in"
		"infix" "init" "inline" "inner" "interface" "internal" "is" "lateinit" "noinline" "object"
		"override" "package" "private" "protected" "public" "reified" "return" "sealed" "suspend"
		"tailrec" "throw" "try" "typealias" "val" "var" "vararg" "when" "where" "while" ""))

; The parameter of a lambda without one, and the value behind a property
((simple_identifier) @variable.implicit
	(#any-of? @variable.implicit "it" "field" ""))
((interpolated_identifier) @variable.implicit
	(#any-of? @variable.implicit "it" "field" ""))

; Names in SCREAMING CASE are likely constants
((simple_identifier) @constant
	(#match? @constant "^[A-Z][A-Z0-9_]+$"))
((interpolated_identifier) @constant
	(#match? @constant "^[A-Z][A-Z0-9_]+$"))

(type_identifier) @type
