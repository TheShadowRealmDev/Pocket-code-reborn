/*
 * Catroid: An on-device visual programming system for Android devices
 * Copyright (C) 2010-2025 The Catrobat Team
 * (<http://developer.catrobat.org/credits>)
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as
 * published by the Free Software Foundation, either version 3 of the
 * License, or (at your option) any later version.
 *
 * An additional term exception under section 7 of the GNU Affero
 * General Public License, version 3, is available at
 * http://developer.catrobat.org/license_additional_term
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */

package org.catrobat.catroid.content.actions;

import com.badlogic.gdx.scenes.scene2d.Action;
import com.badlogic.gdx.scenes.scene2d.actions.SequenceAction;
import com.badlogic.gdx.scenes.scene2d.actions.TemporalAction;
import com.badlogic.gdx.utils.Array;
import com.badlogic.gdx.utils.Pool;

import org.catrobat.catroid.content.ActionFactory;
import org.catrobat.catroid.content.Script;
import org.catrobat.catroid.content.actions.conditional.GlideToAction;

import androidx.annotation.NonNull;

public class ScriptSequenceAction extends SequenceAction {
	private static final int MAX_CHAINED_ACTIONS_PER_TICK = 128;
	private static final int MAX_SCAN_DEPTH = 8;
	private static final int SCAN_BLOCKED = -1;
	private static final int SCAN_INSTANT_NO_SOUND = 0;
	private static final int SCAN_FOUND_SOUND = 1;

	protected final Script script;
	protected int currentActionIndex = 0;

	public ScriptSequenceAction(@NonNull Script script) {
		this.script = script;
	}

	public ScriptSequenceAction(Action action1, @NonNull Script script) {
		super(action1);
		this.script = script;
	}

	public ScriptSequenceAction(Action action1, Action action2, @NonNull Script script) {
		super(action1, action2);
		this.script = script;
	}

	public ScriptSequenceAction(Action action1, Action action2, Action action3, @NonNull Script script) {
		super(action1, action2, action3);
		this.script = script;
	}

	public ScriptSequenceAction(Action action1, Action action2, Action action3, Action action4, @NonNull Script script) {
		super(action1, action2, action3, action4);
		this.script = script;
	}

	public ScriptSequenceAction(Action action1, Action action2, Action action3, Action action4, Action action5, @NonNull Script script) {
		super(action1, action2, action3, action4, action5);
		this.script = script;
	}

	public Script getScript() {
		return script;
	}

	public ScriptSequenceAction clone() {
		ScriptSequenceAction copy = (ScriptSequenceAction) ActionFactory.createScriptSequenceAction(script);
		for (Action childAction : getActions()) {
			copy.addAction(childAction);
		}
		return copy;
	}

	public ScriptSequenceAction cloneAndChangeScript(Script script) {
		ScriptSequenceAction copy = (ScriptSequenceAction) ActionFactory.createScriptSequenceAction(script);
		for (Action childAction : getActions()) {
			copy.addAction(childAction);
		}
		return copy;
	}

	@Override
	public boolean act(float delta) {
		Array<Action> childActions = getActions();
		if (currentActionIndex >= childActions.size) {
			return true;
		}
		Pool pool = getPool();
		setPool(null);
		try {
			int chainedCount = 0;
			while (currentActionIndex < childActions.size) {
				Action current = childActions.get(currentActionIndex);
				if (!current.act(delta)) {
					return false;
				}
				if (getActor() == null) {
					return true;
				}
				currentActionIndex++;
				if (currentActionIndex >= childActions.size) {
					return true;
				}
				chainedCount++;
				if (chainedCount >= MAX_CHAINED_ACTIONS_PER_TICK) {
					return false;
				}
				if (!isInstantSoundAction(current)
						&& !hasUpcomingSoundAction(childActions, currentActionIndex, 0)) {
					return false;
				}
			}
			return true;
		} finally {
			setPool(pool);
		}
	}

	@Override
	public void restart() {
		currentActionIndex = 0;
		super.restart();
	}

	@Override
	public void reset() {
		currentActionIndex = 0;
		super.reset();
	}

	public boolean hasPrioritySound() {
		return hasUpcomingSoundAction(getActions(), currentActionIndex, 0);
	}

	private static boolean hasUpcomingSoundAction(Array<Action> actions, int startIndex, int depth) {
		if (actions == null || depth > MAX_SCAN_DEPTH) {
			return false;
		}
		for (int i = startIndex; i < actions.size; i++) {
			int status = scanForUpcomingSound(actions.get(i), depth);
			if (status == SCAN_FOUND_SOUND) {
				return true;
			}
			if (status == SCAN_BLOCKED) {
				return false;
			}
		}
		return false;
	}

	private static int scanForUpcomingSound(Action action, int depth) {
		if (action == null) {
			return SCAN_INSTANT_NO_SOUND;
		}
		if (depth > MAX_SCAN_DEPTH) {
			return SCAN_BLOCKED;
		}
		if (isInstantSoundAction(action) || isTimedSoundAction(action)) {
			return SCAN_FOUND_SOUND;
		}
		if (action instanceof ScriptSequenceAction) {
			ScriptSequenceAction seq = (ScriptSequenceAction) action;
			Array<Action> nested = seq.getActions();
			for (int i = seq.currentActionIndex; i < nested.size; i++) {
				int status = scanForUpcomingSound(nested.get(i), depth + 1);
				if (status != SCAN_INSTANT_NO_SOUND) {
					return status;
				}
			}
			return SCAN_INSTANT_NO_SOUND;
		}
		if (action instanceof IfLogicAction) {
			IfLogicAction ifAction = (IfLogicAction) action;
			int ifStatus = scanForUpcomingSound(ifAction.getIfAction(), depth + 1);
			int elseStatus = scanForUpcomingSound(ifAction.getElseAction(), depth + 1);
			if (ifStatus == SCAN_FOUND_SOUND || elseStatus == SCAN_FOUND_SOUND) {
				return SCAN_FOUND_SOUND;
			}
			if (ifStatus == SCAN_BLOCKED || elseStatus == SCAN_BLOCKED) {
				return SCAN_BLOCKED;
			}
			return SCAN_INSTANT_NO_SOUND;
		}
		if (action instanceof com.badlogic.gdx.scenes.scene2d.actions.RepeatAction) {
			Action body = ((com.badlogic.gdx.scenes.scene2d.actions.RepeatAction) action).getAction();
			return scanForUpcomingSound(body, depth + 1) == SCAN_FOUND_SOUND
					? SCAN_FOUND_SOUND
					: SCAN_BLOCKED;
		}
		if (action instanceof TemporalAction) {
			if (isBlockingTemporalAction((TemporalAction) action)) {
				return SCAN_BLOCKED;
			}
			return SCAN_INSTANT_NO_SOUND;
		}
		if (action instanceof EventAction) {
			if (action instanceof UserDefinedBrickAction || ((EventAction) action).getWait()) {
				return SCAN_BLOCKED;
			}
			return SCAN_INSTANT_NO_SOUND;
		}
		if (action instanceof ChangeVariableAction
				|| action instanceof SetCameraFocusPointAction
				|| action instanceof SimulateGamepadButtonAction) {
			return SCAN_INSTANT_NO_SOUND;
		}
		return SCAN_BLOCKED;
	}

	private static boolean isInstantSoundAction(Action action) {
		return action instanceof PlaySoundAction
				|| action instanceof PlaySoundAtAction
				|| action instanceof StopSoundAction
				|| action instanceof StopAllSoundsAction
				|| action instanceof SetVolumeToAction
				|| action instanceof ChangeVolumeByNAction;
	}

	private static boolean isTimedSoundAction(Action action) {
		return action instanceof PlayDrumForBeatsAction
				|| action instanceof PlayNoteForBeatsAction;
	}

	private static boolean isBlockingTemporalAction(TemporalAction action) {
		return action.getDuration() > 0f
				|| action instanceof WaitAction
				|| action instanceof GlideToAction
				|| action instanceof VibrateAction
				|| action instanceof TapAtAction
				|| action instanceof SetTextAction
				|| action instanceof PauseForBeatsAction
				|| action instanceof SpeakAndWaitAction
				|| action instanceof SceneStartAction
				|| action instanceof SceneTransitionAction
				|| action instanceof FinishStageAction
				|| action instanceof DeleteThisCloneAction
				|| action instanceof ChooseCameraAction
				|| action instanceof LegoEv3PlayToneAction
				|| action instanceof LegoNxtPlayToneAction
				|| action instanceof PhiroPlayToneAction;
	}
}
