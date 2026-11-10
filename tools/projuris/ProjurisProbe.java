import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

/** Run from the repository root with Java 21. */
class ProjurisProbe {
    public static void main(String[] args) throws Exception {
        Path directory = Path.of("tools", "projuris").toAbsolutePath();
        Process worker = new ProcessBuilder("uv", "run", "--locked", "probe.py")
            .directory(directory.toFile())
            .inheritIO()
            .start();
        try {
            if (!worker.waitFor(90, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Tempo limite do teste Firefox excedido.");
            }
            if (worker.exitValue() != 0) {
                throw new IllegalStateException("O teste Firefox falhou com código " + worker.exitValue());
            }
        } finally {
            if (worker.isAlive()) {
                worker.descendants().forEach(ProcessHandle::destroyForcibly);
                worker.destroyForcibly();
            }
        }
    }
}
