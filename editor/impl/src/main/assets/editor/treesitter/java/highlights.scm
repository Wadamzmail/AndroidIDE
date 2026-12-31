(package_declaration
  name: (_) @package.decl)

; import package.name.Type
(single_type_import
  (scoped_identifier
    scope: (_) @import.package
    name: (_) @import.type))

; import package.name.*
(type_import_on_demand
  (scoped_identifier) @import.package
  (asterisk) @import.member)

; import static package.name.Type.MEMBER
(single_static_import
  (scoped_identifier
    scope: (_) @import.package
    name: (_) @import.type))
((single_static_import
  member: (identifier) @constant)
 (#match? @constant "^_*[A-Z][A-Z\\d_]+$"))
((single_static_import
  member: (identifier) @import.type)
 (#match? @import.type "^[A-Z]"))
(single_static_import
  member: (identifier) @function.invocation.static)

; import static package.name.Type.*
(static_import_on_demand
  (scoped_identifier
    scope: (_) @import.package
    name: (_) @import.type)
  (asterisk) @import.member)

; Methods and Fields

(method_declaration
  name: (identifier) @function.declaration)
(super) @function.builtin
(field_declaration
  (modifiers "static")
  declarator: (variable_declarator
                name: (identifier) @variable.field.static))
(field_declaration
  declarator: (variable_declarator
                name: (identifier) @variable.field))
(constant_declaration
  declarator: (variable_declarator
                name: (identifier) @variable.field.static))
(enum_constant
  name: (identifier) @constant)
(annotation_type_element_declaration
  name: (identifier) @function.declaration)
(record_declaration
  parameters: (formal_parameters
                (formal_parameter
                  name: (identifier) @variable.field)))
(record_declaration ; record R(String... names)
  parameters: (formal_parameters
                (spread_parameter
                  (variable_declarator
                    name: (identifier) @variable.field))))

; Annotations

(annotation
  "@" @attribute
  name: (identifier) @attribute)

(annotation_argument_list
  (element_value_pair
    key: (identifier) @variable.field))

(marker_annotation
  "@" @attribute
  name: (identifier) @attribute)

; Types

; Before the other types, as the first pattern to match a name decides its color
((type_identifier) @type.builtin
 (#match? @type.builtin "^var$"))

(type_parameter
  (type_identifier) @type.parameter)
(type_identifier) @type

(interface_declaration
  name: (identifier) @type)
(class_declaration
  name: (identifier) @type)
(enum_declaration
  name: (identifier) @type)
(record_declaration
  name: (identifier) @type)
(annotation_type_declaration
  name: (identifier) @type)
(record_pattern
  (identifier) @type)

; Outer.Inner, android.R and Build.VERSION
((field_access
  field: (identifier) @type)
 (#match? @type "^([A-Z]|[A-Z][A-Z\\d_$]*[a-z].*|VERSION|VERSION_CODES)$"))
((field_access
  object: (identifier) @type)
 (#match? @type "^[A-Z]"))
((scoped_identifier
  scope: (identifier) @type)
 (#match? @type "^[A-Z]"))
((method_invocation
  object: (identifier) @type)
 (#match? @type "^([A-Z]|[A-Z][A-Z\\d_$]*[a-z].*|UUID|URI|URL|JSON)$"))
((method_reference
  . (identifier) @type)
 (#match? @type "^[A-Z]"))

(constructor_declaration
  name: (identifier) @type.constructor)
(compact_constructor_declaration
  name: (identifier) @type.constructor)

[
  (boolean_type)
  (integral_type)
  (floating_point_type)
  (floating_point_type)
  (void_type)
] @type.builtin

; Variables

; A constant by name only
((local_variable_declaration
  declarator: (variable_declarator
                name: (identifier) @variable))
 (#match? @variable "^_*[A-Z][A-Z\\d_]+$"))

((identifier) @constant
 (#match? @constant "^_*[A-Z][A-Z\\d_]+$"))

((field_access
  field: (identifier) @constant)
 (#match? @constant "^_*[A-Z][A-Z\\d_]+$"))
(field_access
  field: (identifier) @variable.field)

(this) @variable.builtin

; Literals

[
  (hex_integer_literal)
  (decimal_integer_literal)
  (octal_integer_literal)
  (decimal_floating_point_literal)
  (hex_floating_point_literal)
] @number

(character_literal) @string

(string_literal) @string.container
[
  (string_fragment)
  (multiline_string_fragment)
] @string
(escape_sequence) @string.escape
(string_interpolation
  [
    "\\{"
    "}"
  ] @keyword)

[
  (true)
  (false)
  (null_literal)
] @constant.builtin

((block_comment) @comment.documentation
 (#match? @comment.documentation "^/[*][*][^/]"))
[
  (line_comment)
  (block_comment)
] @comment

; Keywords

[
  "@interface"
  "abstract"
  "assert"
  "break"
  "case"
  "catch"
  "class"
  "continue"
  "default"
  "do"
  "else"
  "enum"
  "exports"
  "extends"
  "final"
  "finally"
  "for"
  "if"
  "implements"
  "import"
  "instanceof"
  "interface"
  "module"
  "native"
  "new"
  "non-sealed"
  "open"
  "opens"
  "package"
  "permits"
  "private"
  "protected"
  "provides"
  "public"
  "record"
  "requires"
  "return"
  "sealed"
  "static"
  "strictfp"
  "switch"
  "synchronized"
  "throw"
  "throws"
  "to"
  "transient"
  "transitive"
  "try"
  "uses"
  "volatile"
  "when"
  "while"
  "with"
  "yield"
] @keyword
