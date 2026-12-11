/*
 * Copyright 2011-2025 GatlingCorp (https://gatling.io)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *  http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.gatling.gradle;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.MalformedURLException;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;
import javax.inject.Inject;
import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.InvalidUserDataException;
import org.gradle.api.file.FileCollection;
import org.gradle.api.specs.Specs;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.Optional;
import org.gradle.api.tasks.TaskAction;
import org.gradle.api.tasks.options.Option;
import org.gradle.process.ExecOperations;
import org.gradle.process.ExecResult;
import org.gradle.work.DisableCachingByDefault;

/**
 * Launches gatling-browser's recorder. The recorder comes from the gatling-browser dependency of
 * the project: this plugin doesn't depend on it.
 */
@DisableCachingByDefault(because = "Launching the browser recorder is not a cacheable task")
public class GatlingBrowserRecorderTask extends DefaultTask {

  private static final String BROWSER_RECORDER_CLASS_FILE =
      GatlingPluginExtension.GATLING_BROWSER_RECORDER_CLASS.replace('.', '/') + ".class";

  private String url;

  private String simulationName;

  private String simulationPackage;

  private String recorderArgs;

  private final ExecOperations execOperations;
  private final FileCollection gatlingRuntimeClasspath =
      getProject().getConfigurations().getByName("gatlingRuntimeClasspath");
  private final File projectDir = getProject().getLayout().getProjectDirectory().getAsFile();

  @Inject
  public GatlingBrowserRecorderTask(ExecOperations execOperations) {
    this.execOperations = execOperations;
    getOutputs().upToDateWhen(Specs.satisfyNone());
  }

  @Input
  @Optional
  public String getUrl() {
    return url;
  }

  @Option(option = "url", description = "The URL the recorder's browser opens")
  public void setUrl(String url) {
    this.url = url;
  }

  @Input
  @Optional
  public String getSimulationName() {
    return simulationName;
  }

  @Option(option = "name", description = "The name of the recorded simulation")
  public void setSimulationName(String simulationName) {
    this.simulationName = simulationName;
  }

  @Input
  @Optional
  public String getSimulationPackage() {
    return simulationPackage;
  }

  @Option(option = "package", description = "The package of the recorded simulation")
  public void setSimulationPackage(String simulationPackage) {
    this.simulationPackage = simulationPackage;
  }

  @Input
  @Optional
  public String getRecorderArgs() {
    return recorderArgs;
  }

  @Option(
      option = "args",
      description =
          "Other recorder options, e.g. --args=\"--from 3 --no-validate\". They are split on"
              + " whitespace: a value can't contain a space.")
  public void setRecorderArgs(String recorderArgs) {
    this.recorderArgs = recorderArgs;
  }

  public List<String> createRecorderArgs() {
    List<String> args = new ArrayList<>(Arrays.asList("--project", projectDir.getAbsolutePath()));
    addOption(args, "--url", url);
    addOption(args, "--name", simulationName);
    addOption(args, "--package", simulationPackage);
    if (recorderArgs != null) {
      for (String arg : recorderArgs.trim().split("\\s+")) {
        if (!arg.isEmpty()) {
          args.add(arg);
        }
      }
    }
    return args;
  }

  private static void addOption(List<String> args, String option, String value) {
    if (value != null) {
      args.add(option);
      args.add(value);
    }
  }

  private void checkRecorderIsOnTheClasspath() {
    List<URL> urls = new ArrayList<>();
    for (File file : gatlingRuntimeClasspath.getFiles()) {
      try {
        urls.add(file.toURI().toURL());
      } catch (MalformedURLException e) {
        throw new IllegalStateException(e);
      }
    }
    // no parent: only look at the gatling runtime classpath, not at the plugin's own classpath
    try (URLClassLoader classLoader = new URLClassLoader(urls.toArray(new URL[0]), null)) {
      if (classLoader.findResource(BROWSER_RECORDER_CLASS_FILE) == null) {
        throw new InvalidUserDataException(
            "gatling-browser isn't on the gatling runtime classpath. Add it to your dependencies:"
                + " gatlingImplementation(\"io.gatling:gatling-browser-java:<version>\") for Java"
                + " and Kotlin, or gatlingImplementation(\"io.gatling:gatling-browser:<version>\")"
                + " for Scala.");
      }
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  @TaskAction
  public void gatlingBrowserRecorder() {
    checkRecorderIsOnTheClasspath();
    List<String> args = createRecorderArgs();

    AtomicBoolean recorderExited = new AtomicBoolean();
    AtomicBoolean stoppedWithEnter = new AtomicBoolean();
    if (canStopWithEnter(args)) {
      // Ctrl+C stops the Gradle client at once, and the build runs in another process (the daemon,
      // or the single-use daemon of --no-daemon): the recorder saves its files, but its report
      // never reaches the console. Enter stops the recorder while the client still shows its
      // output.
      getLogger()
          .lifecycle(
              "Press Enter here to stop the recording and see the recorder's report. With Ctrl+C,"
                  + " the recorder saves the recording and the code, but Gradle doesn't show its"
                  + " report.");
      Set<Long> childrenBefore = childProcessIds();
      Thread enterWatcher =
          new Thread(
              () -> {
                if (waitForEnter(recorderExited)) {
                  stoppedWithEnter.set(stopRecorder(childrenBefore));
                }
              },
              "gatling-browser-recorder-enter-watcher");
      enterWatcher.setDaemon(true);
      enterWatcher.start();
    }

    ExecResult result;
    try {
      result =
          execOperations.javaexec(exec -> {
            exec.getMainClass().set(GatlingPluginExtension.GATLING_BROWSER_RECORDER_CLASS);
            exec.setClasspath(gatlingRuntimeClasspath);
            exec.args(args);
            exec.setIgnoreExitValue(true);
          });
    } finally {
      recorderExited.set(true);
    }

    // stopped with Enter, the recorder exits with the code of SIGTERM after its report
    if (result.getExitValue() != 0 && !stoppedWithEnter.get()) {
      throw new GradleException(
          "The browser recorder exited with code "
              + result.getExitValue()
              + ", see its output above.");
    }
  }

  /**
   * Only when the recorder records: --list-steps and --repair stop on their own. Not on Windows,
   * where stopping a process skips its shutdown hooks, so the recorder would lose the recording.
   */
  private static boolean canStopWithEnter(List<String> args) {
    return !args.contains("--list-steps")
        && !args.contains("--repair")
        && !System.getProperty("os.name", "").startsWith("Windows");
  }

  private static Set<Long> childProcessIds() {
    return ProcessHandle.current()
        .children()
        .map(ProcessHandle::pid)
        .collect(Collectors.toCollection(HashSet::new));
  }

  /**
   * Returns true when the user presses Enter while the recorder runs, false when the build's
   * standard input ends first, e.g. in CI.
   */
  private static boolean waitForEnter(AtomicBoolean recorderExited) {
    try {
      int read;
      while ((read = System.in.read()) != -1) {
        if (read == '\n' || read == '\r') {
          return !recorderExited.get();
        }
      }
    } catch (IOException e) {
      // no standard input
    }
    return false;
  }

  /**
   * Sends SIGTERM to the recorder's JVM: its shutdown hook stops the recording, saves the files and
   * prints the report.
   */
  private boolean stopRecorder(Set<Long> childrenBefore) {
    List<ProcessHandle> recorders =
        ProcessHandle.current()
            .children()
            .filter(child -> !childrenBefore.contains(child.pid()))
            .filter(child ->
                child
                    .info()
                    .commandLine()
                    .map(commandLine ->
                        commandLine.contains(GatlingPluginExtension.GATLING_BROWSER_RECORDER_CLASS))
                    .orElse(false))
            .collect(Collectors.toList());
    if (recorders.isEmpty()) {
      getLogger()
          .warn("Can't find the browser recorder's process: close the browser to stop recording.");
      return false;
    }
    getLogger().lifecycle("Stopping the recording...");
    recorders.forEach(ProcessHandle::destroy);
    return true;
  }
}
