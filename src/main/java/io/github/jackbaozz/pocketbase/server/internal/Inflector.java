package io.github.jackbaozz.pocketbase.server.internal;

import java.util.HashMap;
import java.util.Map;

/** PocketBase-compatible transliteration for display names. */
public final class Inflector {
  private static final Map<Integer, String> LETTERS = new HashMap<>();

  static {
    map("äöüß", "ae oe ue ss");
    map("абвгдежзийклмнопрстуфхцчшщъьюя", "a b v g d e zh z i i k l m n o p r s t u f h c ch sh sht y x u q");
    map("ђёєіґїјћыэ", "dj yo ye i g i j c y e");
    map("áàâéèëêæçîíïôóœùúûÿñ", "a a a e e e e ae c i i i o o oe u u u y n");
    map("αάβγδεέζηθιίκλμνξοόπρσςτυύφχψω", "a a v g d e e z i th i i k l m n x o o p r s s t u u f ch ps o");
  }

  private Inflector() {
  }

  private static void map(String letters, String replacements) {
    String[] values = replacements.split(" ");
    for (int i = 0; i < letters.length(); i++) {
      LETTERS.put((int) letters.charAt(i), values[i]);
    }
  }

  public static String slugify(String input, String delimiter) {
    StringBuilder result = new StringBuilder();
    boolean separated = false;
    for (int i = 0; i < input.length();) {
      int cp = input.codePointAt(i);
      i += Character.charCount(cp);
      cp = Character.toLowerCase(cp);
      boolean ascii = cp >= 'a' && cp <= 'z' || cp >= '0' && cp <= '9';
      String mapped = LETTERS.get(cp);
      if (!ascii && mapped == null) {
        separated = result.length() > 0;
        continue;
      }
      if (separated) {
        result.append(delimiter);
        separated = false;
      }
      if (ascii) {
        result.appendCodePoint(cp);
      } else {
        result.append(mapped);
      }
    }
    return result.toString();
  }
}
