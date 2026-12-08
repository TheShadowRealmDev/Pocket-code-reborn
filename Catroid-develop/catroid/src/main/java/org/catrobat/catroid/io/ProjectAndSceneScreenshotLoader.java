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

import android.app.Activity;
import android.graphics.Bitmap;
import android.util.Log;
import android.util.LruCache;
import android.widget.ImageView;

import org.catrobat.catroid.ProjectManager;
import org.catrobat.catroid.R;
import org.catrobat.catroid.ui.UiUtils;
import org.catrobat.catroid.ui.controller.BackpackListManager;
import org.catrobat.catroid.utils.ImageEditing;

import java.io.File;
import java.io.FilenameFilter;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.WeakHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.catrobat.catroid.common.Constants.DEFAULT_IMAGE_EXTENSION;
import static org.catrobat.catroid.common.Constants.SCREENSHOT_AUTOMATIC_FILE_NAME;
import static org.catrobat.catroid.common.Constants.SCREENSHOT_MANUAL_FILE_NAME;
import static org.catrobat.catroid.common.FlavoredConstants.DEFAULT_ROOT_DIRECTORY;

public class ProjectAndSceneScreenshotLoader {

	private class ScreenshotData {
		public String projectName;
		public String sceneName;
		public boolean isBackpackScene;
		public ImageView imageView;

		ScreenshotData(String projectName, String sceneName, boolean isBackpackScene, ImageView imageView) {
			this.projectName = projectName;
			this.sceneName = sceneName;
			this.isBackpackScene = isBackpackScene;
			this.imageView = imageView;
		}
	}

	private static final int POOL_SIZE = 5;
	private static final int MAX_MEMORY_KB = Math.max(32768, (int) (Runtime.getRuntime().maxMemory() / 1024L));
	private static final int CACHE_SIZE_KB = Math.max(4096, MAX_MEMORY_KB / 16);
	private static final Map<ImageView, String> IMAGE_VIEWS =
			Collections.synchronizedMap(new WeakHashMap<ImageView, String>());
	private static final ExecutorService SHARED_EXECUTOR = Executors.newFixedThreadPool(POOL_SIZE);
	private static final LruCache<String, Bitmap> IMAGE_CACHE = new LruCache<String, Bitmap>(CACHE_SIZE_KB) {
		@Override
		protected int sizeOf(String key, Bitmap value) {
			return Math.max(1, value.getByteCount() / 1024);
		}
	};
	private int thumbnailWidth;
	private int thumbnailHeight;

	private static int[] placeholderImages = {R.drawable.catrobat, R.drawable.elephant, R.drawable.lynx,
			R.drawable.panda, R.drawable.pingu, R.drawable.racoon};

	public ProjectAndSceneScreenshotLoader(int thumbnailWidth, int thumbnailHeight) {
		this.thumbnailWidth = thumbnailWidth;
		this.thumbnailHeight = thumbnailHeight;
	}

	private String buildCacheKey(String projectName, String sceneName) {
		String safeProject = projectName != null ? projectName : "";
		String safeScene = sceneName != null ? sceneName : "";
		return safeProject + ":" + safeScene + ":" + thumbnailWidth + "x" + thumbnailHeight;
	}

	public void loadAndShowScreenshot(String projectName, String sceneName, boolean isBackpackScene, ImageView
			imageView) {
		String screenShotKey = buildCacheKey(projectName, sceneName);
		IMAGE_VIEWS.put(imageView, screenShotKey);
		Bitmap bitmap = IMAGE_CACHE.get(screenShotKey);
		if (bitmap != null && !bitmap.isRecycled()) {
			imageView.setImageBitmap(bitmap);
		} else {
			//set a dummy or null in the meantime
			imageView.setImageBitmap(null);
			//queue the loading and showing process
			ScreenshotData screenshotData = new ScreenshotData(projectName, sceneName, isBackpackScene, imageView);
			SHARED_EXECUTOR.submit(new ScreenshotLoader(screenshotData));
		}
	}

	public File getScreenshotFile(String projectName, String sceneName, boolean isBackpackScene) {
		ScreenshotData screenshotData = new ScreenshotData(projectName, sceneName, isBackpackScene, null);
		ScreenshotLoader screenshotLoader = new ScreenshotLoader(screenshotData);
		return screenshotLoader.getScreenshotFile();
	}

	public String getScreenshotSceneName(File projectDir) {
		FilenameFilter filter = new FilenameFilter() {

			public boolean accept(File f, String name) {
				return name.endsWith(DEFAULT_IMAGE_EXTENSION);
			}
		};
		File[] projectScreenshots = projectDir.listFiles(filter);
		if (projectScreenshots == null || projectScreenshots.length != 0) {
			return null;
		}
		List<File> screenshots = new ArrayList<>();
		for (File scene : projectDir.listFiles()) {
			File[] sceneScreenshots = scene.listFiles(filter);
			if (sceneScreenshots != null && sceneScreenshots.length > 0) {
				screenshots.addAll(Arrays.asList(sceneScreenshots));
			}
		}
		if (screenshots.isEmpty()) {
			return null;
		}
		Collections.sort(screenshots, new Comparator<File>() {
			@Override
			public int compare(File screenshot2, File screenshot1) {
				return Long.compare(screenshot1.lastModified(), screenshot2.lastModified());
			}
		});
		for (File screenshot : screenshots) {
			if (screenshot.getName().equals(SCREENSHOT_MANUAL_FILE_NAME)) {
				return screenshot.getParentFile().getName();
			}
		}
		return screenshots.get(0).getParentFile().getName();
	}

	class ScreenshotLoader implements Runnable {
		ScreenshotData projectAndSceneScreenshotData;

		ScreenshotLoader(ScreenshotData screenshotData) {
			this.projectAndSceneScreenshotData = screenshotData;
		}

		@Override
		public void run() {
			if (imageViewReused(projectAndSceneScreenshotData)) {
				return;
			}

			File projectAndSceneImageFile = getScreenshotFile();
			String pathOfScreenshot = projectAndSceneImageFile.getAbsolutePath();

			final Bitmap projectAndSceneImage;
			if (!projectAndSceneImageFile.exists() || ImageEditing.getImageDimensions(pathOfScreenshot)[0] < 0) {
				projectAndSceneImage = null;
			} else {
				projectAndSceneImage = ImageEditing.getScaledBitmapFromPath(pathOfScreenshot, thumbnailWidth, thumbnailHeight,
						ImageEditing.ResizeType.FILL_RECTANGLE_WITH_SAME_ASPECT_RATIO, true);
			}

			String screenshotKey = buildCacheKey(
					projectAndSceneScreenshotData.projectName,
					projectAndSceneScreenshotData.sceneName
			);
			if (projectAndSceneImage != null && !projectAndSceneImage.isRecycled()) {
				IMAGE_CACHE.put(screenshotKey, projectAndSceneImage);
			}
			if (imageViewReused(projectAndSceneScreenshotData)) {
				return;
			}

			Activity uiActivity = UiUtils.getActivityFromView(projectAndSceneScreenshotData.imageView);

			if (uiActivity != null) {
				uiActivity.runOnUiThread(new Runnable() {
					@Override
					public void run() {
						if (imageViewReused(projectAndSceneScreenshotData)) {
							return;
						}
						if (projectAndSceneImage != null) {
							projectAndSceneScreenshotData.imageView.setImageBitmap(projectAndSceneImage);
						} else {
							projectAndSceneScreenshotData.imageView.setImageBitmap(null);
						}
					}
				});
			}
		}

		File getScreenshotFile() {
			File manualScreenshotFile;
			File automaticScreenShotFile;
			if (projectAndSceneScreenshotData.sceneName != null) {
				if (projectAndSceneScreenshotData.isBackpackScene) {
					File sceneDir =
							new File(BackpackListManager.getInstance().backpackSceneDirectory,
							projectAndSceneScreenshotData.sceneName);
					manualScreenshotFile = new File(sceneDir, SCREENSHOT_MANUAL_FILE_NAME);
					automaticScreenShotFile = new File(sceneDir, SCREENSHOT_AUTOMATIC_FILE_NAME);
				} else {
					File sceneDir = new File(new File(DEFAULT_ROOT_DIRECTORY,
							projectAndSceneScreenshotData.projectName), projectAndSceneScreenshotData.sceneName);
					manualScreenshotFile = new File(sceneDir, SCREENSHOT_MANUAL_FILE_NAME);
					automaticScreenShotFile = new File(sceneDir, SCREENSHOT_AUTOMATIC_FILE_NAME);
				}
			} else {
				File projectDir = new File(DEFAULT_ROOT_DIRECTORY, projectAndSceneScreenshotData.projectName);
				manualScreenshotFile = new File(projectDir, SCREENSHOT_MANUAL_FILE_NAME);
				automaticScreenShotFile = new File(projectDir, SCREENSHOT_AUTOMATIC_FILE_NAME);
				if (!automaticScreenShotFile.exists() && !manualScreenshotFile.exists()) {
					int random = new Random().nextInt(placeholderImages.length);
					try {
						ResourceImporter.createImageFileFromResourcesInDirectory(ProjectManager.getInstance().getApplicationContext().getResources(),
								placeholderImages[random],
								projectDir,
								SCREENSHOT_AUTOMATIC_FILE_NAME,
								1);
					} catch (IOException e) {
						Log.e(ProjectAndSceneScreenshotLoader.class.getSimpleName(),
								"Cannot create placeholder image for project" + projectDir.getAbsolutePath(), e);
					}
					automaticScreenShotFile = new File(projectDir, SCREENSHOT_AUTOMATIC_FILE_NAME);
				}
			}

			if (manualScreenshotFile.exists() && manualScreenshotFile.length() > 0) {
				automaticScreenShotFile.delete();
				return manualScreenshotFile;
			} else {
				manualScreenshotFile.delete();
				return automaticScreenShotFile;
			}
		}
	}

	private boolean imageViewReused(ScreenshotData projectScreenshotData) {
		String tag = IMAGE_VIEWS.get(projectScreenshotData.imageView);
		String screenshotKey = buildCacheKey(
				projectScreenshotData.projectName,
				projectScreenshotData.sceneName
		);
		return (tag == null || !tag.equals(screenshotKey));
	}
}
