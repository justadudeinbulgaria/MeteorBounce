/*
 * This file is part of LiquidBounce (https://github.com/CCBlueX/LiquidBounce)
 *
 * Copyright (c) 2015 - 2026 CCBlueX
 *
 * LiquidBounce is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * LiquidBounce is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with LiquidBounce. If not, see <https://www.gnu.org/licenses/>.
 */
package net.ccbluex.liquidbounce;

import net.ccbluex.liquidbounce.utils.client.GitInfo;
import org.jspecify.annotations.NullMarked;

import javax.swing.*;
import java.awt.*;
import java.net.URI;
import java.util.Objects;
import java.util.stream.Stream;

/**
 * This class is for manual open of the jar file.
 * It should not use any other external libraries such as Kotlin stdlib, JavaFX or Minecraft
 * because they are not included in the jar.
 */
@NullMarked
public final class LiquidInstruction {

  private LiquidInstruction() {}

  private static Stream<ImageIcon> loadIcons() {
    return Stream.of(
            "/resources/liquidbounce/icon_64x64.png",
            "/resources/liquidbounce/icon_32x32.png",
            "/resources/liquidbounce/icon_16x16.png"
        ).map(LiquidInstruction.class::getResource)
        .filter(Objects::nonNull)
        .map(ImageIcon::new);
  }

  private static boolean browse(URI uri) {
    try {
      Desktop.getDesktop().browse(uri);
      return true;
    } catch (Exception e) {
      e.printStackTrace();
      return false;
    }
  }

  public static void main(String[] args) {
    var buttons = new String[]{"Get the Fabric installer", "Close"};

    var result = JOptionPane.showOptionDialog(
        null,
        """
            Welcome to %s!

            This file is a Fabric mod for Minecraft 26.2. To use it:
              1. Install Fabric Loader with the Fabric installer.
              2. Put this jar into your .minecraft/mods folder.
              3. Start the Fabric profile with Java 25.

            MeteorBounce is built on LiquidBounce by CCBlueX, Meteor Client, Wurst,
            Wurst7-CevAPI and ThunderHack-Recode. It is not affiliated with them,
            so please do not ask their communities for support with it.
            """.formatted(LiquidBounce.CLIENT_NAME),
        LiquidBounce.CLIENT_NAME + " (" + GitInfo.version() + ")",
        JOptionPane.DEFAULT_OPTION,
        JOptionPane.INFORMATION_MESSAGE,
        loadIcons().findFirst().orElse(null),
        buttons,
        buttons[0]
    );

    if (result == 0) {
      browse(URI.create("https://fabricmc.net/use/installer/"));
    } else {
      System.exit(0);
    }
  }

}
