; Finds what a name is declared as, so that its uses have the same color.

;;; Scopes

; Not an empty file, whose scope would end where it starts
(source_file
	. (_)) @scope.members

[
	(class_declaration)
	(object_declaration)
	(companion_object)
	(object_literal)
] @scope.members

(enum_entry
	(class_body) @scope.members)

[
	(function_declaration)
	(anonymous_function)
	(lambda_literal)
	(getter)
	(setter)
	(secondary_constructor)
	(type_alias)

	(statements)
	(control_structure_body)
	(when_expression)
	(for_statement)
	(catch_block)
] @scope

;;; Definitions. Their color is that of the first pattern in highlights.scm that matches after these,
;;; so both have the same shape.

(type_parameter
	(type_identifier) @definition.parameter)

(enum_entry
	(simple_identifier) @definition.field)

(source_file
	(property_declaration
		(variable_declaration
			(simple_identifier) @definition.field)))
(class_body
	(property_declaration
		(variable_declaration
			(simple_identifier) @definition.field)))
(enum_class_body
	(property_declaration
		(variable_declaration
			(simple_identifier) @definition.field)))
(statements
	(property_declaration
		(variable_declaration
			(simple_identifier) @definition.field)))
(property_declaration
	(multi_variable_declaration
		(variable_declaration
			(simple_identifier) @definition.field)))

(class_parameter
	(binding_pattern_kind)
	. (simple_identifier) @definition.field)
(class_parameter
	. (simple_identifier) @definition.parameter)
(class_parameter
	(modifiers)
	. (simple_identifier) @definition.parameter)

(parameter
	(simple_identifier) @definition.parameter)
(parameter_with_optional_type
	(simple_identifier) @definition.parameter)
(lambda_parameters
	(variable_declaration
		(simple_identifier) @definition.parameter))
(lambda_parameters
	(multi_variable_declaration
		(variable_declaration
			(simple_identifier) @definition.parameter)))

; These are plain text, and hide a property with their name
(for_statement
	(variable_declaration
		(simple_identifier) @definition.parameter))
(for_statement
	(multi_variable_declaration
		(variable_declaration
			(simple_identifier) @definition.parameter)))
(when_subject
	(variable_declaration
		(simple_identifier) @definition.parameter))
(catch_block
	(simple_identifier) @definition.parameter)

;;; References: not the names of functions and members, nor of arguments in "name = value". "it" is
;;; the parameter of the lambda around it, which has no definition.

([
	(additive_expression (simple_identifier) @reference)
	(as_expression (simple_identifier) @reference)
	(assignment (simple_identifier) @reference)
	(check_expression (simple_identifier) @reference)
	(collection_literal (simple_identifier) @reference)
	(comparison_expression (simple_identifier) @reference)
	(conjunction_expression (simple_identifier) @reference)
	(control_structure_body (simple_identifier) @reference)
	(directly_assignable_expression (simple_identifier) @reference)
	(disjunction_expression (simple_identifier) @reference)
	(do_while_statement (simple_identifier) @reference)
	(elvis_expression (simple_identifier) @reference)
	(equality_expression (simple_identifier) @reference)
	(explicit_delegation (simple_identifier) @reference)
	(for_statement (simple_identifier) @reference)
	(function_body (simple_identifier) @reference)
	(function_value_parameters (simple_identifier) @reference)
	(if_expression (simple_identifier) @reference)
	(indexing_expression (simple_identifier) @reference)
	(indexing_suffix (simple_identifier) @reference)
	(interpolated_expression (simple_identifier) @reference)
	(jump_expression (simple_identifier) @reference)
	(multiplicative_expression (simple_identifier) @reference)
	(navigation_expression (simple_identifier) @reference)
	(parenthesized_expression (simple_identifier) @reference)
	(postfix_expression (simple_identifier) @reference)
	(prefix_expression (simple_identifier) @reference)
	(property_declaration (simple_identifier) @reference)
	(property_delegate (simple_identifier) @reference)
	(range_expression (simple_identifier) @reference)
	(range_test (simple_identifier) @reference)
	(spread_expression (simple_identifier) @reference)
	(statements (simple_identifier) @reference)
	(when_condition (simple_identifier) @reference)
	(when_subject (simple_identifier) @reference)
	(while_statement (simple_identifier) @reference)
	(class_parameter (simple_identifier) @reference .)
	(value_argument (simple_identifier) @reference .)
	(infix_expression . (simple_identifier) @reference)
	(infix_expression (simple_identifier) @reference .)
	(interpolated_identifier) @reference
	(type_identifier) @reference
]
	(#not-match? @reference "^it$"))
