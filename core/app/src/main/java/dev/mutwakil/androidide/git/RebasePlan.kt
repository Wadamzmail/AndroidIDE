package dev.mutwakil.androidide.git

import dev.mutwakil.androidide.git.core.models.RebaseAction
import dev.mutwakil.androidide.git.core.models.RebaseStep

/** The steps of an interactive rebase while the user edits them, the oldest first. */
data class RebasePlan(
	val steps: List<RebaseStep>,
) {
	private companion object {
		val JOINING = setOf(RebaseAction.SQUASH, RebaseAction.FIXUP)
	}

	/** Whether every commit that goes into the one before it has one. */
	val isValid: Boolean
		get() = steps.firstOrNull { it.action != RebaseAction.DROP }?.action !in JOINING

	fun move(
		from: Int,
		to: Int,
	): RebasePlan {
		if (to !in steps.indices) return this
		return copy(steps = steps.toMutableList().apply { add(to, removeAt(from)) })
	}

	/** A message that was given for another action is not kept. */
	fun withAction(
		index: Int,
		action: RebaseAction,
	): RebasePlan = change(index) { if (it.action == action) it else it.copy(action = action, message = null) }

	fun withMessage(
		index: Int,
		message: String,
	): RebasePlan = change(index) { it.copy(message = message) }

	private fun change(
		index: Int,
		change: (RebaseStep) -> RebaseStep,
	) = copy(steps = steps.mapIndexed { i, step -> if (i == index) change(step) else step })

	/** The message to start editing with: that of the commit, after those that it is squashed into. */
	fun defaultMessage(index: Int): String {
		val step = steps[index]
		if (step.action != RebaseAction.SQUASH) return step.commit.message
		val group = mutableListOf(step)
		for (i in index - 1 downTo 0) {
			val before = steps[i]
			if (before.action == RebaseAction.DROP) continue
			if (before.action != RebaseAction.FIXUP) group.add(0, before)
			// The message that was given to a squash is that of all before it too
			if (before.action !in JOINING || (before.action == RebaseAction.SQUASH && before.message != null)) break
		}
		return group.joinToString("\n\n") { it.message ?: it.commit.message }
	}
}
