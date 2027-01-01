package forge.adventure.util;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.files.FileHandle;

/** What this personal build of Forge calls itself. */
public class ForkInfo {
    public static final String NAME = "Forge Adventure Commander";
    public static final String DESCRIPTION = "Fork personal basado en Forge";
    /** Where .github/workflows/fork-apk.yml publishes the newest app. Resources still come from Forge's own snapshots. */
    public static final String APK_URL = "https://github.com/SorinJavaMast3r/forge-adventure-commander/releases/latest/download/";
    /** Shown when Forge has changes that this app lacks. The script is in the root of the repository. */
    public static final String UPDATE_NOTICE = "Forge tiene novedades que no han llegado a tu fork de forma automática.\n\n"
            + "Para traer todas las cartas y arreglos, actualiza desde Fedora con tu fork:\n\n"
            + "./actualizar-fork.sh\n\n"
            + "Cuando termine, vuelve a abrir la app y se actualizará.";

    private static String version;

    /** The version of this fork, such as " v1.1.0". The build on GitHub adds the last number. Empty outside Android. */
    public static String version() {
        if (version == null) {
            FileHandle file = Gdx.files.internal("fork-version.txt");
            version = file.exists() ? " v" + file.readString().trim() : "";
        }
        return version;
    }

    private ForkInfo() {
    }
}
