/*
 * Copyright 2026 the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.jmolecules.cli.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import org.jmolecules.codegen.ProjectFiles;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Unit tests for {@link MavenBuildSystem}'s Maven executable detection.
 *
 * @author Tugbanur Bute
 */
class MavenBuildSystemTests {

	@TempDir Path workspace;

	@Test
	void failsWithClearMessageIfNoMavenExecutableFound() throws Exception {

		Files.writeString(workspace.resolve("pom.xml"), "<project/>");

		var files = new ProjectFiles(workspace.toString());
		var buildSystem = new MavenBuildSystem(files, new MetadataCache(files), Map.of());

		assertThatExceptionOfType(BuildSystemException.class)
				.isThrownBy(buildSystem::getClasspath)
				.withMessageContaining("No Maven Wrapper");
	}

	@Test
	void fallsBackToMavenOnPath() throws Exception {

		var bin = Files.createDirectories(workspace.resolve("bin"));
		var mvn = Files.createFile(bin.resolve(mavenExecutableName()));

		assertThat(MavenBuildSystem.detectMavenExecutable(workspace, Map.of("PATH", bin.toString())))
				.isEqualTo(mvn);
	}

	@Test
	void fallsBackToMavenHome() throws Exception {

		var mavenHome = Files.createDirectories(workspace.resolve("maven"));
		var bin = Files.createDirectories(mavenHome.resolve("bin"));
		var mvn = Files.createFile(bin.resolve(mavenExecutableName()));

		assertThat(MavenBuildSystem.detectMavenExecutable(workspace,
				Map.of("MAVEN_HOME", mavenHome.toString())))
				.isEqualTo(mvn);
	}

	@Test
	void prefersMavenHomeOverPath() throws Exception {

		var home = Files.createDirectories(workspace.resolve("maven/bin"));
		var homeMvn = Files.createFile(home.resolve(mavenExecutableName()));

		var other = Files.createDirectories(workspace.resolve("other"));
		Files.createFile(other.resolve(mavenExecutableName()));

		var env = Map.of("MAVEN_HOME", workspace.resolve("maven").toString(), "PATH", other.toString());

		assertThat(MavenBuildSystem.detectMavenExecutable(workspace, env)).isEqualTo(homeMvn);
	}

	@Test
	void findsMavenOnPathRegardlessOfVariableNameCasing() throws Exception {

		var bin = Files.createDirectories(workspace.resolve("bin"));
		var mvn = Files.createFile(bin.resolve(mavenExecutableName()));

		assertThat(MavenBuildSystem.detectMavenExecutable(workspace, Map.of("Path", bin.toString())))
				.isEqualTo(mvn);
	}

	private static String mavenExecutableName() {
		return System.getProperty("os.name").toLowerCase().contains("win") ? "mvn.cmd" : "mvn";
	}
}
