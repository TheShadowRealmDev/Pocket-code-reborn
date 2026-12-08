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

package org.catrobat.catroid.utils;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.util.Log;

import org.catrobat.catroid.CatroidApplication;
import org.catrobat.catroid.ProjectManager;
import org.catrobat.catroid.R;
import org.catrobat.catroid.common.Constants;
import org.catrobat.catroid.content.Project;
import org.catrobat.catroid.formulaeditor.Formula;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static org.catrobat.catroid.utils.NumberFormats.toMetricUnitRepresentation;
import static org.catrobat.catroid.utils.NumberFormats.trimTrailingCharacters;

public final class ShowTextUtils {
	private static final String TAG = ShowTextUtils.class.getSimpleName();
	private static final Map<String, Typeface> TYPEFACE_CACHE = new ConcurrentHashMap<>();
	public static final int DEFAULT_TEXT_SIZE = 45;
	public static final float DEFAULT_X_OFFSET = 3.0f;

	public static final int ALIGNMENT_STYLE_LEFT = 0;
	public static final int ALIGNMENT_STYLE_CENTERED = 1;
	public static final int ALIGNMENT_STYLE_RIGHT = 2;

	private ShowTextUtils() {
	}

	public static int[] calculateColorRGBs(String color) {
		int[] rgb = new int[3];
		int colorValue = Integer.parseInt(color.substring(1), 16);
		rgb[0] = (colorValue & 0xFF0000) >> 16;
		rgb[1] = (colorValue & 0xFF00) >> 8;
		rgb[2] = (colorValue & 0xFF);
		return rgb;
	}

	public static float sanitizeTextSize(float textSize) {
		if (textSize > DEFAULT_TEXT_SIZE * 100.0f) {
			return DEFAULT_TEXT_SIZE * 25.0f;
		}
		if (textSize > 0 && textSize < DEFAULT_TEXT_SIZE * 0.05f) {
			return DEFAULT_TEXT_SIZE * 0.25f;
		}
		return textSize;
	}

	public static boolean isValidColorString(String color) {
		return (color != null && color.length() == 7 && color.matches("#[A-F0-9a-f]+"));
	}

	public static int calculateAlignmentValuesForText(Paint paint, int bitmapWidth, int alignment) {
		switch (alignment) {
			case ALIGNMENT_STYLE_LEFT:
				paint.setTextAlign(Paint.Align.LEFT);
				return 0;
			case ALIGNMENT_STYLE_RIGHT:
				paint.setTextAlign(Paint.Align.RIGHT);
				return bitmapWidth;
			default:
				paint.setTextAlign(Paint.Align.CENTER);
				return bitmapWidth / 2;
		}
	}

	private static String convertToEnglishDigits(String value) {
		return value
				// Eastern-Arabic ٠
				.replace("١", "1").replace("٢", "2").replace("٣", "3").replace("٤", "4").replace("٥", "5")
				.replace("٦", "6").replace("٧", "7").replace("٨", "8").replace("٩", "9").replace("٠", "0")
				// Farsi
				.replace("۱", "1").replace("۲", "2").replace("۳", "3").replace("۴", "4").replace("۵", "5")
				.replace("۶", "6").replace("۷", "7").replace("۸", "8").replace("۹", "9").replace("۰", "0")
				// Hindi
				.replace("१", "1").replace("२", "2").replace("३", "3").replace("४", "4").replace("५", "5")
				.replace("६", "6").replace("७", "7").replace("८", "8").replace("९", "9").replace("०", "0")
				// Assamese and Bengali
				.replace("১", "1").replace("২", "2").replace("৩", "3").replace("৪", "4").replace("৫", "5")
				.replace("৬", "6").replace("৭", "7").replace("৮", "8").replace("৯", "9").replace("০", "0")
				// Tamil
				.replace("௧", "1").replace("௦", "0").replace("௨", "2").replace("௩", "3").replace("௪", "4")
				.replace("௫", "5").replace("௬", "6").replace("௭", "7").replace("௮", "8").replace("௯", "9")
				// Gujarati
				.replace("૧", "1").replace("૨", "2").replace("૩", "3").replace("૪", "4").replace("૫", "5")
				.replace("૬", "6").replace("૭", "7").replace("૮", "8").replace("૯", "9").replace("૦", "0");
	}

	public static boolean isNumberAndInteger(String variableValue) {
		double variableValueIsNumber = 0;

		if (variableValue.matches("-?\\d+(\\.\\d+)?")) {
			variableValueIsNumber = Double.parseDouble(convertToEnglishDigits(variableValue));
		} else {
			return false;
		}

		return ((int) variableValueIsNumber) - variableValueIsNumber == 0;
	}

	public static String getStringAsInteger(String variableValue) {
		return Integer.toString((int) Double.parseDouble(convertToEnglishDigits(variableValue)));
	}

	public static String convertColorToString(int color) {
		return String.format("#%02X%02X%02X", Color.red(color), Color.green(color), Color.blue(color));
	}

	public static String convertStringToMetricRepresentation(String value) {
		String result = value;
		try {
			result = toMetricUnitRepresentation(Integer.parseInt(value));
		} catch (NumberFormatException ignored) {
		}
		return result;
	}

	public static String convertObjectToString(Object object) {
		if (object instanceof Boolean) {
			return new AndroidStringProvider(CatroidApplication.getAppContext())
					.getTrueOrFalse((Boolean) object);
		} else {
			return convertStringToMetricRepresentation(trimTrailingCharacters(object.toString()));
		}
	}

	public static boolean isValidTtfFontFile(File fontFile) {
		if (fontFile == null || !fontFile.isFile() || fontFile.length() < 12) {
			return false;
		}
		byte[] header = new byte[4];
		try (FileInputStream fis = new FileInputStream(fontFile)) {
			if (fis.read(header) != 4) {
				return false;
			}
		} catch (IOException e) {
			return false;
		}
		boolean isTrueType = (header[0] == 0x00 && header[1] == 0x01 && header[2] == 0x00 && header[3] == 0x00)
				|| (header[0] == 't' && header[1] == 'r' && header[2] == 'u' && header[3] == 'e');
		if (!isTrueType) {
			return false;
		}
		try {
			return Typeface.createFromFile(fontFile) != null;
		} catch (RuntimeException e) {
			return false;
		}
	}

	public static Typeface loadProjectFontTypeface(String fontFileName) {
		if (fontFileName == null || fontFileName.trim().isEmpty()) {
			return null;
		}
		if (fontFileName.contains("/") || fontFileName.contains("\\") || fontFileName.contains("..")) {
			return null;
		}
		Project project = ProjectManager.getInstance().getCurrentProject();
		if (project == null || project.getDirectory() == null) {
			return null;
		}
		File fontFile = new File(new File(project.getDirectory(), Constants.FONT_DIRECTORY_NAME), fontFileName);
		if (!fontFile.isFile() || !fontFile.exists()) {
			return null;
		}
		String cacheKey = fontFile.getAbsolutePath() + ":" + fontFile.lastModified();
		Typeface cached = TYPEFACE_CACHE.get(cacheKey);
		if (cached != null) {
			return cached;
		}
		try {
			Typeface typeface = Typeface.createFromFile(fontFile);
			if (typeface != null) {
				TYPEFACE_CACHE.put(cacheKey, typeface);
			}
			return typeface;
		} catch (RuntimeException e) {
			Log.w(TAG, "Cannot load font: " + fontFileName, e);
			return null;
		}
	}

	public static class AndroidStringProvider implements Formula.StringProvider {
		private final String trueString;
		private final String falseString;

		public AndroidStringProvider(Context context) {
			this.trueString = context.getString(R.string.formula_editor_true);
			this.falseString = context.getString(R.string.formula_editor_false);
		}

		@Override
		public String getTrueOrFalse(Boolean value) {
			if (value) {
				return trueString;
			} else {
				return falseString;
			}
		}
	}
}
