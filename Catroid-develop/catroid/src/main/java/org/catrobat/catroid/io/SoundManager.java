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
package org.catrobat.catroid.io;

import android.media.AudioAttributes;
import android.media.MediaMetadataRetriever;
import android.media.MediaPlayer;
import android.media.SoundPool;
import android.os.SystemClock;
import android.util.Log;

import org.catrobat.catroid.common.SoundInfo;
import org.catrobat.catroid.content.MediaPlayerWithSoundDetails;
import org.catrobat.catroid.content.SoundBackup;
import org.catrobat.catroid.content.SoundFilePathWithSprite;
import org.catrobat.catroid.content.Sprite;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;

import androidx.annotation.VisibleForTesting;

/**
 * As long as both OpenGL render() and StageDialog access the SoundManager, the public methods have to stay
 * synchronized.
 */
public class SoundManager {
	public static final int MAX_MEDIA_PLAYERS = 12;

	private static final int SOUND_POOL_MAX_STREAMS = 16;
	private static final int MAX_SOUND_POOL_SAMPLES = 48;
	private static final long SOUND_POOL_MAX_DURATION_MS = 4500L;
	private static final long SOUND_POOL_MAX_FILE_BYTES = 2L * 1024L * 1024L;
	private static final long STREAM_EXPIRY_GRACE_MS = 250L;

	private static final String TAG = SoundManager.class.getSimpleName();
	private static final SoundManager INSTANCE = new SoundManager();

	private static final AudioAttributes GAME_AUDIO_ATTRIBUTES = new AudioAttributes.Builder()
			.setUsage(AudioAttributes.USAGE_GAME)
			.setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
			.build();

	private static final class ActivePoolStream {
		final int streamId;
		final String path;
		final Sprite sprite;
		long expiresAtMs;

		ActivePoolStream(int streamId, String path, Sprite sprite, long expiresAtMs) {
			this.streamId = streamId;
			this.path = path;
			this.sprite = sprite;
			this.expiresAtMs = expiresAtMs;
		}
	}

	private final List<MediaPlayerWithSoundDetails> mediaPlayers = new CopyOnWriteArrayList<>();
	private float volume = 70.0f;

	private final Set<SoundFilePathWithSprite> recentlyStoppedSoundfilePaths = new HashSet<>();
	private final Map<String, Long> durationCache = new ConcurrentHashMap<>();

	private final Map<String, Integer> soundPoolSampleIds = new HashMap<>();
	private final Map<Integer, String> sampleIdToPath = new HashMap<>();
	private final Set<Integer> readySampleIds = new HashSet<>();
	private final Set<String> failedSoundPoolPaths = new HashSet<>();
	private final List<ActivePoolStream> activePoolStreams = new ArrayList<>();

	private SoundPool soundPool = null;
	private long sessionId = 0L;
	private boolean poolPaused = false;
	private long poolPausedAtMs = 0L;

	private final ExecutorService mediaExecutor = Executors.newFixedThreadPool(4, createDaemonFactory("Ascended-MediaAudio"));
	private final ExecutorService preloadExecutor = Executors.newSingleThreadExecutor(createDaemonFactory("Ascended-SoundPreload"));

	private static ThreadFactory createDaemonFactory(final String prefix) {
		final AtomicInteger counter = new AtomicInteger(1);
		return runnable -> {
			Thread thread = new Thread(runnable, prefix + "-" + counter.getAndIncrement());
			thread.setDaemon(true);
			return thread;
		};
	}

	@VisibleForTesting
	public SoundManager() {
	}

	public static SoundManager getInstance() {
		return INSTANCE;
	}

	public void preloadSoundsForScene(List<Sprite> sprites) {
		if (sprites == null || sprites.isEmpty()) {
			return;
		}
		final Set<String> uniquePaths = new LinkedHashSet<>();
		for (Sprite sprite : sprites) {
			if (sprite == null || sprite.getSoundList() == null) {
				continue;
			}
			for (SoundInfo soundInfo : sprite.getSoundList()) {
				if (soundInfo == null || soundInfo.isMidiFile()) {
					continue;
				}
				File file = soundInfo.getFile();
				if (file != null) {
					String path = file.getAbsolutePath();
					if (path != null && !path.isEmpty()) {
						uniquePaths.add(path);
					}
				}
			}
		}
		if (uniquePaths.isEmpty()) {
			return;
		}

		final long targetSessionId;
		synchronized (this) {
			ensureSoundPoolLocked();
			targetSessionId = this.sessionId;
		}

		preloadExecutor.execute(() -> {
			for (String path : uniquePaths) {
				if (isSessionStale(targetSessionId)) {
					return;
				}
				long durationMs = measureSoundDurationMs(path);
				if (isSoundPoolEligible(path, durationMs)) {
					requestSoundPoolLoad(path, targetSessionId);
				}
			}
		});
	}

	private synchronized boolean isSessionStale(long targetSessionId) {
		return this.sessionId != targetSessionId;
	}

	private void scheduleSinglePreload(final String path, final long targetSessionId) {
		if (path == null || path.isEmpty()) {
			return;
		}
		preloadExecutor.execute(() -> {
			if (isSessionStale(targetSessionId)) {
				return;
			}
			long durationMs = measureSoundDurationMs(path);
			if (isSoundPoolEligible(path, durationMs)) {
				requestSoundPoolLoad(path, targetSessionId);
			}
		});
	}

	private void requestSoundPoolLoad(String path, long targetSessionId) {
		synchronized (this) {
			if (sessionId != targetSessionId || failedSoundPoolPaths.contains(path)) {
				return;
			}
			if (soundPoolSampleIds.containsKey(path) || soundPoolSampleIds.size() >= MAX_SOUND_POOL_SAMPLES) {
				return;
			}
			SoundPool pool = ensureSoundPoolLocked();
			if (pool == null) {
				return;
			}
			try {
				int sampleId = pool.load(path, 1);
				if (sampleId > 0) {
					soundPoolSampleIds.put(path, sampleId);
					sampleIdToPath.put(sampleId, path);
				} else {
					failedSoundPoolPaths.add(path);
				}
			} catch (Exception e) {
				failedSoundPoolPaths.add(path);
				Log.w(TAG, "SoundPool.load failed for '" + path + "'", e);
			}
		}
	}

	private SoundPool ensureSoundPoolLocked() {
		if (soundPool != null) {
			return soundPool;
		}
		final long createdSessionId = this.sessionId;
		try {
			final SoundPool createdPool = new SoundPool.Builder()
					.setMaxStreams(SOUND_POOL_MAX_STREAMS)
					.setAudioAttributes(GAME_AUDIO_ATTRIBUTES)
					.build();
			createdPool.setOnLoadCompleteListener((pool, sampleId, status) -> {
				synchronized (SoundManager.this) {
					if (sessionId != createdSessionId || soundPool != createdPool) {
						return;
					}
					String path = sampleIdToPath.get(sampleId);
					if (status == 0) {
						readySampleIds.add(sampleId);
					} else if (path != null) {
						soundPoolSampleIds.remove(path);
						sampleIdToPath.remove(sampleId);
						failedSoundPoolPaths.add(path);
						Log.w(TAG, "SoundPool load error status=" + status + " for '" + path + "'");
					}
				}
			});
			soundPool = createdPool;
		} catch (Throwable t) {
			Log.w(TAG, "Unable to initialize SoundPool", t);
		}
		return soundPool;
	}

	private boolean isSoundPoolEligible(String path, long durationMs) {
		if (path == null || path.isEmpty() || durationMs <= 0L || durationMs > SOUND_POOL_MAX_DURATION_MS) {
			return false;
		}
		File file = new File(path);
		return file.exists() && file.length() > 0L && file.length() <= SOUND_POOL_MAX_FILE_BYTES;
	}

	private long measureSoundDurationMs(String path) {
		if (path == null || path.isEmpty()) {
			return 0L;
		}
		Long cached = durationCache.get(path);
		if (cached != null) {
			return cached;
		}
		File file = new File(path);
		if (!file.exists() || file.length() <= 0L) {
			return 0L;
		}
		MediaMetadataRetriever retriever = new MediaMetadataRetriever();
		try {
			retriever.setDataSource(path);
			String durStr = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
			if (durStr != null) {
				long durMs = Long.parseLong(durStr);
				if (durMs > 0L) {
					durationCache.put(path, durMs);
					return durMs;
				}
			}
		} catch (Exception e) {
			Log.w(TAG, "MediaMetadataRetriever failed for '" + path + "'", e);
		} finally {
			try {
				retriever.release();
			} catch (Exception ignored) {
			}
		}
		return 0L;
	}

	private void pruneExpiredPoolStreamsLocked() {
		if (poolPaused || activePoolStreams.isEmpty()) {
			return;
		}
		long now = SystemClock.elapsedRealtime();
		Iterator<ActivePoolStream> iterator = activePoolStreams.iterator();
		while (iterator.hasNext()) {
			ActivePoolStream stream = iterator.next();
			if (now > stream.expiresAtMs + STREAM_EXPIRY_GRACE_MS) {
				iterator.remove();
			}
		}
	}

	public synchronized void playSoundFile(String soundFilePath, Sprite sprite) {
		playSoundFileWithStartTime(soundFilePath, sprite, 0);
	}

	public synchronized void playSoundFileWithStartTime(String soundFilePath,
			Sprite sprite, int startTimeInMilSeconds) {
		if (soundFilePath == null || soundFilePath.isEmpty()) {
			return;
		}
		stopSameSoundInSprite(soundFilePath, sprite);

		int clampedStartMs = Math.max(0, startTimeInMilSeconds);
		if (clampedStartMs == 0 && !failedSoundPoolPaths.contains(soundFilePath)) {
			Integer sampleId = soundPoolSampleIds.get(soundFilePath);
			if (sampleId != null && readySampleIds.contains(sampleId) && soundPool != null) {
				pruneExpiredPoolStreamsLocked();
				float scalar = volume * 0.01f;
				int streamId = soundPool.play(sampleId, scalar, scalar, 1, 0, 1.0f);
				if (streamId != 0) {
					Long cachedDur = durationCache.get(soundFilePath);
					long durMs = cachedDur != null && cachedDur > 0L ? cachedDur : SOUND_POOL_MAX_DURATION_MS;
					activePoolStreams.add(new ActivePoolStream(
							streamId,
							soundFilePath,
							sprite,
							SystemClock.elapsedRealtime() + durMs
					));
					if (poolPaused) {
						soundPool.pause(streamId);
					}
					return;
				}
			} else if (sampleId == null && soundPoolSampleIds.size() < MAX_SOUND_POOL_SAMPLES) {
				Long cachedDur = durationCache.get(soundFilePath);
				if (cachedDur == null || isSoundPoolEligible(soundFilePath, cachedDur)) {
					ensureSoundPoolLocked();
					scheduleSinglePreload(soundFilePath, sessionId);
				}
			}
		}

		playWithMediaPlayerAsync(soundFilePath, sprite, clampedStartMs);
	}

	private void playWithMediaPlayerAsync(final String soundFilePath, final Sprite sprite, final int startTimeMs) {
		final MediaPlayerWithSoundDetails mediaPlayer = getAvailableMediaPlayer();
		if (mediaPlayer == null) {
			return;
		}

		final long capturedSessionId = this.sessionId;
		final long generation = mediaPlayer.beginPrepare(sprite, soundFilePath, startTimeMs);

		mediaExecutor.execute(() -> {
			boolean ok = false;
			try {
				mediaPlayer.setAudioAttributes(GAME_AUDIO_ATTRIBUTES);
				mediaPlayer.setDataSource(soundFilePath);
				mediaPlayer.prepare();
				ok = true;
			} catch (Exception exception) {
				Log.e(TAG, "Couldn't play sound file '" + soundFilePath + "'", exception);
			}

			synchronized (SoundManager.this) {
				if (mediaPlayer.isPendingRelease()) {
					safeResetAndRelease(mediaPlayer);
					return;
				}
				if (!ok
						|| SoundManager.this.sessionId != capturedSessionId
						|| mediaPlayer.getGeneration() != generation
						|| mediaPlayer.isCancelled()) {
					safeReset(mediaPlayer);
					return;
				}

				mediaPlayer.setPreparing(false);
				mediaPlayer.setPrepared(true);
				float scalar = volume * 0.01f;
				mediaPlayer.setVolume(scalar, scalar);
				if (startTimeMs > 0) {
					mediaPlayer.seekTo(startTimeMs);
				}
				if (!mediaPlayer.isPaused()) {
					mediaPlayer.start();
				}
			}
		});
	}

	public synchronized void stopSameSoundInSprite(String pathToSoundFile, Sprite sprite) {
		if (pathToSoundFile == null) {
			return;
		}
		pruneExpiredPoolStreamsLocked();
		if (soundPool != null && !activePoolStreams.isEmpty()) {
			Iterator<ActivePoolStream> iterator = activePoolStreams.iterator();
			while (iterator.hasNext()) {
				ActivePoolStream stream = iterator.next();
				if (stream.sprite == sprite && pathToSoundFile.equals(stream.path)) {
					soundPool.stop(stream.streamId);
					iterator.remove();
					if (sprite != null) {
						recentlyStoppedSoundfilePaths.add(new SoundFilePathWithSprite(pathToSoundFile, sprite));
					}
				}
			}
		}

		for (MediaPlayerWithSoundDetails mediaPlayer : mediaPlayers) {
			if (mediaPlayer.isPendingRelease() || mediaPlayer.isCancelled()) {
				continue;
			}
			String playerPath = mediaPlayer.getPathToSoundFile();
			if (mediaPlayer.getStartedBySprite() == sprite && pathToSoundFile.equals(playerPath)) {
				if (mediaPlayer.isPreparing()) {
					mediaPlayer.setCancelled(true);
					if (sprite != null) {
						recentlyStoppedSoundfilePaths.add(new SoundFilePathWithSprite(playerPath, sprite));
					}
				} else if (mediaPlayer.isPlaying()) {
					mediaPlayer.stop();
					mediaPlayer.setPaused(false);
					if (sprite != null) {
						recentlyStoppedSoundfilePaths.add(new SoundFilePathWithSprite(playerPath, sprite));
					}
				} else if (mediaPlayer.isPaused()) {
					safeReset(mediaPlayer);
					if (sprite != null) {
						recentlyStoppedSoundfilePaths.add(new SoundFilePathWithSprite(playerPath, sprite));
					}
				}
			}
		}
	}

	public synchronized Set<SoundFilePathWithSprite> getRecentlyStoppedSoundfilePaths() {
		return recentlyStoppedSoundfilePaths;
	}

	public float getDurationOfSoundFile(String pathToSoundfile) {
		long durationMs = measureSoundDurationMs(pathToSoundfile);
		if (durationMs > 0L) {
			return (float) durationMs;
		}
		synchronized (this) {
			MediaPlayerWithSoundDetails mediaPlayer = getAvailableMediaPlayer();
			float duration = 0f;
			if (mediaPlayer != null) {
				try {
					mediaPlayer.setDataSource(pathToSoundfile);
					mediaPlayer.prepare();
					duration = mediaPlayer.getDuration();
					mediaPlayer.stop();
				} catch (Exception exception) {
					Log.e(TAG, "Couldn't probe duration for '" + pathToSoundfile + "'", exception);
				} finally {
					safeReset(mediaPlayer);
				}
			}
			return duration;
		}
	}

	private MediaPlayerWithSoundDetails getAvailableMediaPlayer() {
		for (MediaPlayerWithSoundDetails mediaPlayer : mediaPlayers) {
			if (!mediaPlayer.isPendingRelease()
					&& !mediaPlayer.isPreparing()
					&& !mediaPlayer.isPaused()
					&& !mediaPlayer.isPlaying()) {
				safeReset(mediaPlayer);
				return mediaPlayer;
			}
		}

		if (mediaPlayers.size() < MAX_MEDIA_PLAYERS) {
			MediaPlayerWithSoundDetails mediaPlayer = new MediaPlayerWithSoundDetails();
			mediaPlayers.add(mediaPlayer);
			float volumeScalar = volume * 0.01f;
			try {
				mediaPlayer.setVolume(volumeScalar, volumeScalar);
			} catch (IllegalStateException ignored) {
			}
			return mediaPlayer;
		}
		Log.d(TAG, "All MediaPlayer instances in use");
		return null;
	}

	public synchronized void setVolume(float volume) {
		if (volume > 100.0f) {
			volume = 100.0f;
		} else if (volume < 0.0f) {
			volume = 0.0f;
		}

		this.volume = volume;
		float volumeScalar = volume * 0.01f;
		for (MediaPlayerWithSoundDetails mediaPlayer : mediaPlayers) {
			if (!mediaPlayer.isPendingRelease() && !mediaPlayer.isPreparing()) {
				try {
					mediaPlayer.setVolume(volumeScalar, volumeScalar);
				} catch (IllegalStateException ignored) {
				}
			}
		}
		if (soundPool != null) {
			pruneExpiredPoolStreamsLocked();
			for (ActivePoolStream stream : activePoolStreams) {
				soundPool.setVolume(stream.streamId, volumeScalar, volumeScalar);
			}
		}
	}

	public synchronized float getVolume() {
		return this.volume;
	}

	public synchronized void clear() {
		sessionId++;
		if (soundPool != null) {
			try {
				soundPool.release();
			} catch (Exception e) {
				Log.w(TAG, "Error releasing SoundPool on clear", e);
			}
			soundPool = null;
		}
		soundPoolSampleIds.clear();
		sampleIdToPath.clear();
		readySampleIds.clear();
		failedSoundPoolPaths.clear();
		activePoolStreams.clear();
		durationCache.clear();
		poolPaused = false;
		poolPausedAtMs = 0L;

		for (MediaPlayerWithSoundDetails mediaPlayer : mediaPlayers) {
			if (mediaPlayer.isPreparing()) {
				mediaPlayer.setPendingRelease(true);
				mediaPlayer.setCancelled(true);
			} else {
				safeResetAndRelease(mediaPlayer);
			}
		}
		mediaPlayers.clear();
		recentlyStoppedSoundfilePaths.clear();
	}

	public synchronized void pause() {
		pruneExpiredPoolStreamsLocked();
		if (soundPool != null && !poolPaused) {
			poolPaused = true;
			poolPausedAtMs = SystemClock.elapsedRealtime();
			soundPool.autoPause();
		}

		for (MediaPlayerWithSoundDetails mediaPlayer : mediaPlayers) {
			if (mediaPlayer.isPendingRelease() || mediaPlayer.isCancelled()) {
				continue;
			}
			if (mediaPlayer.isPreparing()) {
				mediaPlayer.setPaused(true);
			} else if (mediaPlayer.isPlaying()) {
				mediaPlayer.pause();
				mediaPlayer.setPaused(true);
			}
		}
	}

	public synchronized void resume() {
		if (soundPool != null && poolPaused) {
			long pausedDelta = Math.max(0L, SystemClock.elapsedRealtime() - poolPausedAtMs);
			for (ActivePoolStream stream : activePoolStreams) {
				stream.expiresAtMs += pausedDelta;
			}
			soundPool.autoResume();
			poolPaused = false;
		}

		for (MediaPlayerWithSoundDetails mediaPlayer : mediaPlayers) {
			if (mediaPlayer.isPendingRelease() || mediaPlayer.isCancelled()) {
				continue;
			}
			if (mediaPlayer.isPaused()) {
				mediaPlayer.setPaused(false);
				if (!mediaPlayer.isPreparing() && mediaPlayer.isPrepared() && !mediaPlayer.isPlaying()) {
					mediaPlayer.start();
				}
			}
		}
	}

	public synchronized void stopAllSounds() {
		if (soundPool != null) {
			for (ActivePoolStream stream : activePoolStreams) {
				soundPool.stop(stream.streamId);
			}
			activePoolStreams.clear();
		}

		for (MediaPlayerWithSoundDetails mediaPlayer : mediaPlayers) {
			if (mediaPlayer.isPendingRelease()) {
				continue;
			}
			if (mediaPlayer.isPreparing()) {
				mediaPlayer.setCancelled(true);
				mediaPlayer.setPaused(false);
			} else if (mediaPlayer.isPlaying()) {
				mediaPlayer.stop();
				mediaPlayer.setPaused(false);
			} else if (mediaPlayer.isPaused()) {
				safeReset(mediaPlayer);
			}
		}
	}

	public synchronized List<SoundBackup> getPlayingSoundBackups() {
		List<SoundBackup> backupList = new ArrayList<>();
		for (MediaPlayerWithSoundDetails mediaPlayer : mediaPlayers) {
			if (mediaPlayer.isPendingRelease() || mediaPlayer.isCancelled()) {
				continue;
			}
			if (mediaPlayer.isPlaying() || mediaPlayer.isPaused()) {
				backupList.add(new SoundBackup(
						mediaPlayer.getPathToSoundFile(),
						mediaPlayer.getStartedBySprite(),
						mediaPlayer.getCurrentPosition()
				));
			} else if (mediaPlayer.isPreparing() && mediaPlayer.getPathToSoundFile() != null) {
				backupList.add(new SoundBackup(
						mediaPlayer.getPathToSoundFile(),
						mediaPlayer.getStartedBySprite(),
						mediaPlayer.getPendingStartTimeMs()
				));
			}
		}
		return backupList;
	}

	public List<MediaPlayerWithSoundDetails> getMediaPlayers() {
		return mediaPlayers;
	}

	private static void safeReset(MediaPlayerWithSoundDetails mediaPlayer) {
		try {
			mediaPlayer.reset();
		} catch (Exception ignored) {
		}
	}

	private static void safeResetAndRelease(MediaPlayerWithSoundDetails mediaPlayer) {
		try {
			mediaPlayer.reset();
		} catch (Exception ignored) {
		}
		try {
			mediaPlayer.release();
		} catch (Exception ignored) {
		}
	}
}
