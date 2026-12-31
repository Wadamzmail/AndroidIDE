; from https://github.com/nvim-treesitter/nvim-treesitter/blob/eedb7b9c69b13afe86461b0742266bb62b811ece/queries/java/locals.scm
; SCOPES
; declarations
(program) @scope
(class_declaration) @scope ; whole declaration because of its type parameters
(interface_declaration) @scope
(class_declaration
  body: (_) @scope.members)
(interface_declaration
  body: (_) @scope.members)
(object_creation_expression ; anonymous class
  (class_body) @scope.members)
(enum_constant
  body: (_) @scope.members)
(record_declaration
  body: (_) @scope.members)
(enum_declaration
  body: (_) @scope.members)
(record_declaration) @scope ; whole declaration because of its components
(lambda_expression) @scope
(enhanced_for_statement) @scope

; block
(block) @scope

; if/else
(if_statement) @scope ; if+else
(if_statement
  consequence: (_) @scope) ; if body in case there are no braces
(if_statement
  alternative: (_) @scope) ; else body in case there are no braces

; try/catch
(try_statement) @scope ; covers try+catch, individual try and catch are covered by (block)
(catch_clause) @scope ; needed because `Exception` variable

; switch
(switch_rule) @scope ; pattern variables of a label
(switch_block) @scope ; a variable of one group is visible in the next ones
(switch_block_statement_group
  (switch_label (pattern))) @scope ; but not a pattern variable

; loops
(for_statement) @scope ; whole for_statement because loop iterator variable
(for_statement         ; "for" body in case there are no braces
  body: (_) @scope)
(do_statement
  body: (_) @scope)
(do_statement ; a condition that is false after the loop
  condition: (parenthesized_expression
               [
                 (instanceof_expression)
                 (binary_expression
                   operator: "&&")
               ]) @scope)
(while_statement ; pattern variables of a condition that is true in the body
  condition: (condition
               [
                 (instanceof_expression)
                 (binary_expression
                   operator: "&&")
               ])) @scope
(while_statement
  body: (_) @scope)

; expressions, whose pattern variables are not visible after them
(variable_declarator
  value: (_) @scope)
(expression_statement) @scope
(assert_statement) @scope

; Functions

(constructor_declaration) @scope
(method_declaration) @scope


; DEFINITIONS
(local_variable_declaration
  declarator: (variable_declarator
                name: (identifier) @definition.var))
(formal_parameter
  name: (identifier) @definition.var)
(spread_parameter ; String... names
  (variable_declarator
    name: (identifier) @definition.var))
(catch_formal_parameter
  name: (identifier) @definition.var)
(inferred_parameters (identifier) @definition.var) ; (x,y) -> ...
(lambda_expression
    parameters: (identifier) @definition.var) ; x -> ...
(enhanced_for_statement ; for (var item : items) {
  name: (identifier) @definition.var)

(instanceof_expression ; o instanceof String s
  name: (identifier) @definition.var)
(type_pattern ; case String s ->
  (identifier) @definition.var)
(record_pattern_component ; Point(int x, var y)
  (identifier) @definition.var)

(field_declaration
  declarator: (variable_declarator
                name: (identifier) @definition.field))
(constant_declaration ; field of an interface
  declarator: (variable_declarator
                name: (identifier) @definition.field))
(enum_constant
  name: (identifier) @definition.field)

; A definition whose last word is also that of a reference is only for those references. One of a
; `member` is in the scope of the members around it, not in the scope of its own declaration.

(method_declaration
  (modifiers "static")
  name: (identifier) @definition.member.method)
((single_static_import
  member: (identifier) @definition.member.method)
 (#match? @definition.member.method "^[a-z]"))

(type_parameters ; each is visible in the bounds of those before it, but not in annotations
  (type_parameter
    (type_identifier) @definition.list.type))

; REFERENCES

(type_identifier) @reference.type

; Names after a dot or before the arguments of a call are not those of variables. The first pattern
; to match a name decides its color, so these are before the one for the other names.

; Type.method()
((method_invocation
  object: [
    (identifier) @_type
    (field_access
      field: (identifier) @_type)
  ]
  name: (identifier) @function.invocation.static)
 (#match? @_type "^([A-Z]|[A-Z][A-Z\\d_$]*[a-z].*|UUID|URI|URL|JSON)$"))
(method_invocation
  !object
  name: (identifier) @reference.method)
(method_invocation
  name: (identifier) @function.invocation)
(method_reference
  "::"
  (identifier) @function.invocation)

; Type.field
((field_access
  object: [
    (identifier) @_type
    (field_access
      field: (identifier) @_type)
  ]
  field: (identifier) @variable.field.static)
 (#match? @_type "^[A-Z][A-Z\\d_$]*[a-z]")
 (#match? @variable.field.static "^[a-z]"))
; R.id.name
((field_access
  object: (field_access
            object: [
              (identifier) @_r
              (field_access
                field: (identifier) @_r)
            ])
  field: (identifier) @variable.field.static)
 (#match? @_r "^R$"))
; R.id
((field_access
  object: [
    (identifier) @_r
    (field_access
      field: (identifier) @_r)
  ]
  field: (identifier) @type)
 (#match? @_r "^R$"))

(identifier) @reference
