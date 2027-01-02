#!/usr/bin/env python3
"""The same expression must report the same diagnostic after a silent inference pass."""
from pathlib import Path
from textwrap import indent
import json
import sys
import tempfile

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent / "support"))
from check_batch import command_many

# The original checker gate still checks these programs intact. Moving a
# declaration or statement into an expression would test a different rule.
FIXED = {
    "executable clauses require the original function and position": """
        clause_placement clause_nested clause_late clause_order
        clause_bool clause_side_effect clause_result_entry clause_result_scope
        clause_result_unit clause_result_shadow
        clause_exit_fact clause_mutation
    """,
    "match labels, branch bindings or exhaustiveness require a match statement": """
        missing_case duplicate_case wrong_case_type wrong_branch_binder match_nullable
        contract_match_scrutinee match_several_cases_binder match_several_cases_duplicate
        match_several_cases_missing match_several_cases_wrong_type
    """,
    "rule applies to a binding, parameter, assignment or capture, not its RHS alone": """
        nonnullable_null field_shadow let_reassign param_reassign unit_bind payload_assign
        duplicate_local unknown_type let_field_assign for_var_assign capture_mutable lambda_context_mutable
        generic_scope_leak callable_throws_java_exception nullable_join_compound
        list_to_mutable_rejected nested_list_mutability_invariant contract_no_downcast
        assign_unknown_field compound_assign_unknown_field function_map_key_written modulo_assign_text
        local_self_initializer java_serializable_list java_comparable_class
    """,
    "parameter default rules depend on the declaration or function value signature": """
        default_non_trailing default_lambda default_reference default_contract
        default_earlier default_type default_foreign default_not_enough
        default_throws default_java_checked default_field_throws
    """,
    "catch alternative reachability, member access or propagation is the subject": """
        catch_group_duplicate catch_group_subtype catch_group_supertype catch_group_shadow
        catch_group_type catch_group_no_throw catch_group_member catch_group_partial
    """,
    "declared key type or narrowed case is the subject": """
        float_key_nested float_key_forward float_key_recursive float_key_case
    """,
    "a Data conformance, key signature or named copy of a declared record": """
        data_reserved data_var data_identity data_variant
        data_function data_foreign data_parent data_duplicate
        data_with_collision data_generic_key data_float_key data_forward_key
    """,
    "nested function visibility, capture, flow and placement": """
        local_captures_var local_writes_var local_forward_call local_late_capture
        local_outside_block local_shadows_arg local_body_throws local_call_throws
        local_break local_missing_return local_fn_no_body local_fn_outside
        local_fn_checked_reference
    """,
    "Bytes declarations and operation signatures": """
        bytes_reserved bytes_bad_index bytes_bad_slice bytes_cannot_order
    """,
    "return, reachability, loop or throw rule needs its enclosing control flow": """
        wrong_return no_truthiness unreachable break_outside missing_return return_outside
        while_true_break_missing_return unit_return_value throw_plain_class expected_argument_wins
    """,
    "contract, conformance or generic declaration is the error": """
        wrong_throws_type generic_application_default_error generic_constraint generic_operator
        generic_duplicate_parameter generic_equality_no_requires generic_ordering_needs_comparable
        generic_equality_needs_equatable generic_comparable_forwarding generic_sort_needs_comparable
        contract_with_fields contract_mixed_bodies contract_missing_method contract_wrong_signature
        contract_more_throws conform_to_plain_class contract_generic contract_generic_conforming
        contract_as_bound class_as_bound contract_type_test contract_conforms_to_contract
        contract_retroactive_syntax contract_retroactive contract_conforms_to_java nullable_generic_equatable
    """,
    "module cycle, declaration collision, forward reference or cross-statement order": """
        modules_cycle/main forward_reference forward_reference_initializer
        toplevel_initializer_error_continues duplicate_builtin duplicate_import_type
        duplicate_import_func duplicate_import_var
    """,
    "checked effect depends on its declaring function, catch or rethrows scope": """
        throws_unhandled jvm_throws_unhandled std_require_declares_throws
        rethrows_without_throwing_parameter callable_throws_call_unhandled rethrows_throws_on_its_own
        rethrows_call_unhandled catch_never_thrown catch_never_thrown_inner_try throws_unused_checked
        java_exception_message_join error_class_catch_unreachable error_class_unhandled
    """,
    "flow fact depends on previous tests, assignments, narrowings or a field": """
        std_find_groups_group_nullable elif_var_from_narrowed elif_lambda_narrowed
        elif_var_binding_no_narrowing var_narrowing_ends_at_assignment
        var_narrowing_assignment_does_not_narrow var_narrowing_compound_ends
        var_narrowing_loop_assigns var_narrowing_while_assigns var_narrowing_while_condition
        var_narrowing_nested_loop var_narrowing_continue_assigns var_narrowing_break_assigns
        var_narrowing_branch_assigns var_narrowing_elif_assigns var_narrowing_else_assigns
        var_narrowing_match_assigns var_narrowing_try_assigns_catch var_narrowing_try_assigns_finally
        var_narrowing_catch_assigns_finally var_narrowing_leaving_branch_in_try
        var_narrowing_module_var var_narrowing_field var_narrowing_leaving_branch_in_catch
        var_narrowing_leaving_branch_before_finally var_narrowing_nested_branch_assigns
        var_narrowing_finally_assigns var_narrowing_catch_assigns var_narrowing_inner_finally_assigns
        var_narrowing_assigned_in_pass
    """,
}
# When the offending expression comes before another statement, take the
# binding by name. No failing statement is left in a program's prefix.
BINDINGS = {
    "generic_map_key_method": "tally", "generic_inference_lost_error": "x", "generic_inference_lost_error_lambda": "a",
    "std_max_by_key_needs_comparable": "last", "if_expression_condition": "label",
    "if_expression_branch_mismatch": "label", "if_expression_missing_else": "label",
    "if_expression_unit_branch": "label", "if_expression_only_null": "missing",
    "if_expression_elif_narrowing": "size", "if_expression_else_after_elif": "greeting",
    "function_map_key_inferred": "m", "function_map_key_generic": "s",
    "parse_or_null_unchecked": "total", "to_float_or_null_unchecked": "half",
    "hex_literal_range": "wide", "hex_literal_int32_range": "argb",
}


KEEP_TARGET = {
    "short_if_result", "callback_collection_element", "callback_collection_key", "callback_collection_nullable",
}


def extract(name, program):
    lines = [line for line in program.splitlines() if line.strip() and not line.lstrip().startswith("#")]
    if name == "nullable_task_result":
        # Supply its scope parameter without running anything.
        start = next(i for i, s in enumerate(lines) if s.startswith("func body"))
        return ("\n".join(lines[:start]) + "\nfunc makeScope() -> concurrent.Scope throws Error:\n"
                '    throw Error("unreachable")\nlet s = makeScope()\n', lines[start + 1].strip()[7:])
    if name == "nonnull_compare_null":
        return "let n: Int = 1\n", lines[-1].strip().removeprefix("return ")
    index = len(lines) - 1
    if name in BINDINGS:
        index = next(i for i, s in enumerate(lines) if s.startswith("let " + BINDINGS[name]))
    elif name == "generic_inference_unit":
        index -= 1
    prefix = "\n".join(lines[:index]) + "\n"
    line = lines[index]
    assert not line.startswith(" "), (name, line)
    if line.startswith("let "):
        expr = line.split(" = ", 1)[1]
        if expr.startswith("if "):
            for more in lines[index + 1:]:
                if not more.startswith((" ", "elif ", "else:")):
                    break
                expr += "\n" + more
        if name in KEEP_TARGET:
            # The error is inside a callback. Keep the declared input or row
            # type in every position without leaving the bad binding behind.
            target = line.split(" = ", 1)[0].split(": ", 1)[1]
            prefix += f"func needsTarget(value: {target}) -> Int:\n    return 0\n"
            expr = f"needsTarget({expr})"
        if name == "to_float_or_null_unchecked":
            prefix += "func needsFloat(value: Float) -> Float:\n    return value\n"
            expr = f"needsFloat({expr})"
        if name == "hex_literal_int32_range":
            prefix += "func needs32(value: Int32) -> Int32:\n    return value\n"
            expr = f"needs32({expr})"
    elif line.startswith("print("):
        expr = line[6:-1]
    else:
        expr = line
    return prefix, expr


def positions(expr):
    # Do not supply a type to an expression originally checked without one.
    binding = "let probeValue = " + expr
    # A bare 'if' parses as a statement, so keep a multiline expression
    # inside a top-level statement where it has to produce a value.
    yield "statement", "if true:\n" + indent(binding, "    ") if expr.startswith("if ") else expr
    yield "initializer", binding
    yield "function", "func probeFunction() -> Unit:\n" + indent(binding, "    ")
    yield "method", "class ProbeClass:\n    func probeMethod() -> Unit:\n" + indent(binding, "        ")
    yield "lambda", "let probeLambda = fn() => " + expr
    yield "branch", "let probeBranch = if true:\n" + indent(expr, "    ") + "\nelse:\n    0"


# A valid RHS can still be a bad assignment. Moving just a return to
# module scope also loses the function's effect boundary. Keep those
# declarations intact and move them only to scopes that admit declarations.
KEEP_DECLARATION = {
    "callback_collection_bound", "callback_collection_conflict", "callback_collection_function",
    "callback_collection_mixed", "callback_collection_scalar", "short_if_throws", "callback_collection_effect",
}


def probes(name, source):
    if name not in KEEP_DECLARATION:
        prefix, expr = extract(name, source)
        return prefix, positions(expr)
    lines = source.splitlines(keepends=True)
    start = max(i for i, line in enumerate(lines) if line.startswith(("let ", "func ")))
    declaration = "".join(lines[start:])
    return "".join(lines[:start]), [
        ("module", declaration),
        ("function", "func probeFunction() -> Unit:\n" + indent(declaration, "    ")),
        ("method", "class ProbeClass:\n    func probeMethod() -> Unit:\n" + indent(declaration, "        ")),
        ("branch", "func probeBranch() -> Unit:\n    if true:\n" + indent(declaration, "        ")),
    ]


def main():
    cases = json.loads((HERE / "cases.json").read_text(encoding="utf-8"))
    excluded = {name for group in FIXED.values() for name in group.split()}
    names = {case["file"][:-4] for case in cases}
    assert not excluded - names, sorted(excluded - names)
    assert (KEEP_TARGET | KEEP_DECLARATION) <= names - excluded
    assert KEEP_TARGET.isdisjoint(KEEP_DECLARATION)
    failures = []
    with tempfile.TemporaryDirectory(prefix="sprig-positions-") as work:
        cells = {}
        for case in cases:
            name = case["file"][:-4]
            if name in excluded:
                continue
            prefix, variants = probes(name, (HERE / case["file"]).read_text(encoding="utf-8"))
            for position, body in variants:
                path = Path(work) / f"{name}_{position}.spr"
                path.write_text(prefix + body + "\n", encoding="utf-8")
                cells[path] = (case["expected_diagnostic"], prefix.count("\n"))
        accepted = []
        commands = [["check", path] for path in cells]
        for path, result in zip(cells, command_many(commands, timeout=60), strict=True):
            expected, first = cells[path]
            data = json.loads(result.stdout)
            codes = [d["code"] for d in data["diagnostics"] if d["range"]["start"]["line"] >= first]
            if result.returncode == 0:
                accepted.append(path)
            if result.returncode != 1 or expected not in codes:
                failures.append(f"{path.stem}: expected {expected}, got {codes}")
        # Positive runtime, site and example cases already go through javac in
        # their own gates. Here even a wrongly accepted negative must build.
        if accepted:
            builds = command_many([["build", path] for path in accepted], timeout=60)
            for path, build in zip(accepted, builds, strict=True):
                codes = [d["code"] for d in json.loads(build.stdout)["diagnostics"]]
                if build.returncode or any(c in ("SPR-JVM-INTERNAL", "SPR-JVM-COMPILE") for c in codes):
                    failures.append(f"{path.stem}: accepted but build failed: {codes}")
    print(f"diagnostic positions: {len(cells)} cells, {len(excluded)} fixed cases, {len(failures)} failures")
    if failures:
        raise SystemExit("\n".join(failures))


if __name__ == "__main__":
    main()
