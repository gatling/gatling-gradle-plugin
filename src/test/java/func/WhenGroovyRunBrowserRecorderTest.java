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
package func;

import static io.gatling.gradle.GatlingPlugin.GATLING_BROWSER_RECORDER_TASK_NAME;
import static org.assertj.core.api.Assertions.assertThat;
import static org.gradle.testkit.runner.TaskOutcome.FAILED;
import static org.gradle.testkit.runner.TaskOutcome.SUCCESS;

import helper.GatlingFuncTestBase;
import java.io.File;
import java.io.IOException;
import org.gradle.testkit.runner.BuildResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

// gatling-browser isn't a dependency of these builds: a fake recorder main class, compiled from the
// gatling source set, prints its arguments and where logback.xml is loaded from
class WhenGroovyRunBrowserRecorderTest extends GatlingFuncTestBase {

  @BeforeEach
  void setUp() {
    prepareGroovyTestWithJava("/gradle-layout");
  }

  private void writeFakeRecorder() {
    writeFile(
        new File(srcDir, "io/gatling/browser/recorder/BrowserRecorder.java"),
        """
        package io.gatling.browser.recorder;

        import java.util.Arrays;

        public class BrowserRecorder {
          public static void main(String[] args) {
            System.out.println("@@@@ args=" + Arrays.asList(args));
            System.out.println(
                "@@@@ logback=" + BrowserRecorder.class.getClassLoader().getResource("logback.xml"));
            if (Arrays.asList(args).contains("--fail")) {
              System.err.println("Unknown or incomplete option: --fail");
              System.exit(3);
            }
          }
        }
        """);
  }

  private String projectPath() throws IOException {
    return projectDir.getCanonicalPath();
  }

  @Test
  void shouldBeRegisteredInTheGatlingGroup() {
    BuildResult result = executeGradle("tasks", "--group=Gatling");

    assertThat(result.getOutput())
        .contains(
            GATLING_BROWSER_RECORDER_TASK_NAME
                + " - Launch the browser recorder (gatling-browser)");
  }

  @Test
  void shouldFailWhenGatlingBrowserIsMissing() {
    BuildResult result = executeGradleAndFail(GATLING_BROWSER_RECORDER_TASK_NAME, "--name=Shop");

    assertThat(result.task(":" + GATLING_BROWSER_RECORDER_TASK_NAME).getOutcome())
        .isEqualTo(FAILED);
    assertThat(result.getOutput())
        .contains("gatling-browser isn't on the gatling runtime classpath")
        .contains("gatlingImplementation(\"io.gatling:gatling-browser-java:<version>\")")
        .contains("gatlingImplementation(\"io.gatling:gatling-browser:<version>\")")
        .doesNotContain("@@@@ args=");
  }

  @ParameterizedTest(name = "Gradle {0}")
  @MethodSource("supportedGradleVersions")
  void shouldPassTheCommandLineOptions(String gradleVersion) throws IOException {
    writeFakeRecorder();

    BuildResult result =
        createRunner(
                GATLING_BROWSER_RECORDER_TASK_NAME,
                "--url=https://example.com/shop",
                "--name=Checkout",
                "--package=com.example",
                "--args= --from 3   --mask card ")
            .withGradleVersion(gradleVersion)
            .build();

    assertThat(result.task(":" + GATLING_BROWSER_RECORDER_TASK_NAME).getOutcome())
        .isEqualTo(SUCCESS);
    assertThat(result.getOutput())
        .contains(
            "@@@@ args=[--project, "
                + projectPath()
                + ", --url, https://example.com/shop, --name, Checkout, --package, com.example,"
                + " --from, 3, --mask, card]");
  }

  @Test
  void shouldOnlyPassTheOptionsThatAreSet() throws IOException {
    writeFakeRecorder();

    BuildResult result = executeGradle(GATLING_BROWSER_RECORDER_TASK_NAME, "--name=Checkout");

    assertThat(result.getOutput())
        .contains("press Enter here, to stop the recording")
        .contains("@@@@ args=[--project, " + projectPath() + ", --name, Checkout]");
  }

  @Test
  void shouldPassTheBuildScriptProperties() throws IOException {
    writeFakeRecorder();
    appendToBuildFile(
        """
        tasks.gatlingBrowserRecorder {
          url = 'https://example.com'
          simulationName = 'Browse'
          simulationPackage = 'com.example.browser'
          recorderArgs = '--headless'
        }
        """);

    BuildResult result = executeGradle(GATLING_BROWSER_RECORDER_TASK_NAME);

    assertThat(result.getOutput())
        .contains(
            "@@@@ args=[--project, "
                + projectPath()
                + ", --url, https://example.com, --name, Browse, --package, com.example.browser,"
                + " --headless]");
  }

  @Test
  void shouldRunOnTheGatlingRuntimeClasspathWithTheGatlingResources() throws IOException {
    writeFakeRecorder();

    BuildResult result = executeGradle(GATLING_BROWSER_RECORDER_TASK_NAME, "--name=Checkout");

    assertThat(result.task(":processGatlingResources").getOutcome()).isEqualTo(SUCCESS);
    assertThat(result.getOutput())
        .contains(
            "@@@@ logback="
                + new File(buildDir.getCanonicalFile(), "resources/gatling/logback.xml").toURI());
  }

  @Test
  void shouldFailWhenTheRecorderExitsWithAnError() {
    writeFakeRecorder();

    BuildResult result =
        executeGradleAndFail(
            GATLING_BROWSER_RECORDER_TASK_NAME, "--name=Checkout", "--args=--fail");

    assertThat(result.getOutput())
        .contains("Unknown or incomplete option: --fail")
        .contains("The browser recorder exited with code 3, see its output above.");
  }

  @Test
  void shouldNotOfferToStopWithEnterWhenListingSteps() {
    writeFakeRecorder();

    BuildResult result =
        executeGradle(GATLING_BROWSER_RECORDER_TASK_NAME, "--name=Checkout", "--args=--list-steps");

    assertThat(result.getOutput()).doesNotContain("Press Enter");
  }

  @Test
  void shouldBeCompatibleWithTheConfigurationCache() throws IOException {
    writeFakeRecorder();
    String[] arguments = {
      GATLING_BROWSER_RECORDER_TASK_NAME,
      "--name=Checkout",
      "--args=--no-validate",
      "--configuration-cache"
    };
    executeGradle(arguments);
    BuildResult result = executeGradle(arguments);

    assertThat(result.getOutput())
        .contains("Reusing configuration cache")
        .contains("@@@@ args=[--project, " + projectPath() + ", --name, Checkout, --no-validate]");
  }
}
