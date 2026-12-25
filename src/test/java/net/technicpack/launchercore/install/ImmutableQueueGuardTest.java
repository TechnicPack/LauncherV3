package net.technicpack.launchercore.install;

import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import net.technicpack.launchercore.install.tasks.IInstallTask;
import org.junit.jupiter.api.Test;

class ImmutableQueueGuardTest {
  @Test
  void installTasksQueueRejectsMutationOnceExecutionStarts() {
    InstallTasksQueue<Void> queue = new InstallTasksQueue<>(null);

    queue.beginTaskExecution(new NoOpTask("running"));

    assertThrows(IllegalStateException.class, () -> queue.addTask(new NoOpTask("later")));
    assertThrows(IllegalStateException.class, () -> queue.addNextTask(new NoOpTask("sooner")));
  }

  private static class NoOpTask implements IInstallTask<Void> {
    private final String description;

    private NoOpTask(String description) {
      this.description = description;
    }

    @Override
    public String getTaskDescription() {
      return description;
    }

    @Override
    public float getTaskProgress() {
      return 0;
    }

    @Override
    public void runTask(InstallTasksQueue<Void> queue) throws IOException {}
  }
}
