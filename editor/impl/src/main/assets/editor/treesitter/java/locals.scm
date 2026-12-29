; from https://github.com/nvim-treesitter/nvim-treesitter/blob/eedb7b9c69b13afe86461b0742266bb62b811ece/queries/java/locals.scm
; SCOPES
; declarations
(program) @scope
(class_declaration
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

; REFERENCES
(identifier) @reference