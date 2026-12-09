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

package org.catrobat.catroid.content;

import android.media.MediaPlayer;

public class MediaPlayerWithSoundDetails extends MediaPlayer {
	private Sprite startedBySprite = null;
	private String pathToSoundFile = null;
	private volatile boolean preparing = false;
	private volatile boolean prepared = false;
	private volatile boolean paused = false;
	private volatile boolean cancelled = false;
	private volatile boolean pendingRelease = false;
	private long generation = 0L;
	private int pendingStartTimeMs = 0;

	public Sprite getStartedBySprite() {
		return startedBySprite;
	}

	public void setStartedBySprite(Sprite startedBySprite) {
		this.startedBySprite = startedBySprite;
	}

	public String getPathToSoundFile() {
		return pathToSoundFile;
	}

	public void setPathToSoundFile(String pathToSoundFile) {
		this.pathToSoundFile = pathToSoundFile;
	}

	public synchronized long beginPrepare(Sprite sprite, String path, int startTimeMs) {
		this.startedBySprite = sprite;
		this.pathToSoundFile = path;
		this.pendingStartTimeMs = Math.max(0, startTimeMs);
		this.preparing = true;
		this.prepared = false;
		this.paused = false;
		this.cancelled = false;
		this.pendingRelease = false;
		return ++this.generation;
	}

	public boolean isPreparing() {
		return preparing;
	}

	public void setPreparing(boolean preparing) {
		this.preparing = preparing;
	}

	public boolean isPrepared() {
		return prepared;
	}

	public void setPrepared(boolean prepared) {
		this.prepared = prepared;
	}

	public boolean isPaused() {
		return paused;
	}

	public void setPaused(boolean paused) {
		this.paused = paused;
	}

	public boolean isCancelled() {
		return cancelled;
	}

	public void setCancelled(boolean cancelled) {
		this.cancelled = cancelled;
	}

	public boolean isPendingRelease() {
		return pendingRelease;
	}

	public void setPendingRelease(boolean pendingRelease) {
		this.pendingRelease = pendingRelease;
	}

	public synchronized long getGeneration() {
		return generation;
	}

	public int getPendingStartTimeMs() {
		return pendingStartTimeMs;
	}

	@Override
	public void release() {
		super.release();
		clearData();
	}

	@Override
	public void reset() {
		super.reset();
		clearData();
	}

	private void clearData() {
		startedBySprite = null;
		pathToSoundFile = null;
		preparing = false;
		prepared = false;
		paused = false;
		cancelled = false;
		pendingStartTimeMs = 0;
	}
}
