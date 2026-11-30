/*
 * Copyright 2024 the original author or authors.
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

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.MalformedURLException;
import java.net.URI;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.TreeMap;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.apache.maven.shared.invoker.DefaultInvocationRequest;
import org.apache.maven.shared.invoker.DefaultInvoker;
import org.apache.maven.shared.invoker.InvocationRequest;
import org.apache.maven.shared.invoker.Invoker;
import org.jmolecules.codegen.Dependency;
import org.jmolecules.codegen.ProjectFiles;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.util.function.SingletonSupplier;

/**
 * @author Oliver Drotbohm
 */
class MavenBuildSystem implements BuildSystem {

	private static final Logger LOG = LoggerFactory.getLogger(MavenBuildSystem.class.getName());

	private final ProjectFiles fileSystem;
	private final MetadataCache cache;
	private final Path mavenExecutable;
	private final Path dependencies, classpath, effectivePom;

	private final Supplier<List<Dependency>> calculatedDependencies;
	private final Supplier<URL[]> calculatedClasspath;

	private final Supplier<Void> dependenciesLookup, classpathLookup, effectivePomLookup;

	private final PomUpdater updater;

	private boolean offline;

	/**
	 * @param publisher
	 */
	MavenBuildSystem(ProjectFiles fileSystem, MetadataCache cache) {
		this(fileSystem, cache, System.getenv());
	}

	MavenBuildSystem(ProjectFiles fileSystem, MetadataCache cache, Map<String, String> env) {

		this.fileSystem = fileSystem;
		this.mavenExecutable = detectMavenExecutable(fileSystem.getProjectRoot(), env);

		this.cache = cache;

		this.dependencies = cache.resolveInternal("dependencies");
		this.classpath = cache.resolveInternal("classpath");
		this.effectivePom = cache.resolveInternal("effective-pom.xml");

		this.dependenciesLookup = SingletonSupplier.of(() -> {

			if (!Files.exists(dependencies)) {
				calculateDependencies();
			}

			return null;
		});

		this.classpathLookup = SingletonSupplier.of(() -> {

			if (!Files.exists(classpath)) {
				calculateClasspath();
			}

			return null;
		});

		this.effectivePomLookup = SingletonSupplier.of(() -> {

			if (!Files.exists(effectivePom)) {
				calculateEffectivePom();
			}

			return null;
		});

		this.calculatedDependencies = SingletonSupplier.of(() -> {
			dependenciesLookup.get();
			return parseDependencies(dependencies);
		});

		this.calculatedClasspath = SingletonSupplier.of(() -> {

			classpathLookup.get();
			return parseClasspath(classpath);
		});

		this.updater = new PomUpdater(fileSystem);
	}

	/*
	 * (non-Javadoc)
	 * @see org.jmolecules.cli.build.BuildSystem#getDependencies()
	 */
	@Override
	public List<Dependency> getDependencies() {
		return calculatedDependencies.get();
	}

	@Override
	public void initialize() {
		cache.clearCaches();
	}

	@Override
	public void setOffline(boolean offline) {
		this.offline = offline;
	}

	@Override
	public void refresh() {

		calculateDependencies();
		calculateClasspath();
	}

	/*
	 * (non-Javadoc)
	 * @see org.jmolecules.cli.core.BuildSystem#compile()
	 */
	@Override
	public void compile() {

		LOG.info("☕️ Compiling project…");

		InvocationRequest request = new DefaultInvocationRequest();
		request.setPomFile(fileSystem.resolve("pom.xml").toFile());
		request.addArg("clean");
		request.addArg("compile");
		request.setInputStream(InputStream.nullInputStream());

		executeOrThrow(request, "clean compile", "Project compilation failed.", LOG::info);
	}

	/*
	 * (non-Javadoc)
	 * @see org.jmolecules.cli.build.BuildSystem#getClasspath()
	 */
	@Override
	public URL[] getClasspath() {
		return calculatedClasspath.get();
	}

	/*
	 * (non-Javadoc)
	 * @see org.jmolecules.cli.build.BuildSystem#getRawClasspath()
	 */
	@Override
	public String getRawClasspath() {
		try {
			return Files.readString(classpath);
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	/*
	 * (non-Javadoc)
	 * @see org.jmolecules.cli.build.BuildSystem#getClasses()
	 */
	@Override
	public Path getClasses() {
		return fileSystem.resolve("target/classes");
	}

	/*
	 * (non-Javadoc)
	 * @see org.jmolecules.cli.build.BuildSystem#getTestClasses()
	 */
	@Override
	public Path getTestClasses() {
		return fileSystem.resolve("target/testClasses");
	}

	private Void calculateDependencies() {

		LOG.info("☕️️ Updating Maven dependencies to ({}).", dependencies);

		Properties properties = new Properties();
		properties.setProperty("outputFile", dependencies.toFile().getAbsolutePath());

		InvocationRequest request = new DefaultInvocationRequest();
		request.setPomFile(fileSystem.resolve("pom.xml").toFile());
		request.addArg("dependency:list");
		request.addArg("-Dsort");
		request.addArg("-Dscan=false");
		request.setInputStream(InputStream.nullInputStream());
		request.setProperties(properties);

		executeOrThrow(request, "dependency:list", "Project dependencies could not be resolved properly.", LOG::debug);

		return null;
	}

	private void calculateClasspath() {

		LOG.info("☕️️ Calculating classpath ({}).", classpath);

		Properties properties = new Properties();
		properties.setProperty("mdep.outputFile", classpath.toFile().getAbsolutePath());
		properties.setProperty("scan", "false");

		InvocationRequest request = new DefaultInvocationRequest();
		request.setPomFile(fileSystem.resolve("pom.xml").toFile());
		request.addArg("dependency:build-classpath");
		request.setInputStream(InputStream.nullInputStream());
		request.setProperties(properties);

		executeOrThrow(request, "dependency:build-classpath", "Project classpath could not be resolved properly.",
				LOG::debug);
	}

	private void calculateEffectivePom() {

		LOG.info("☕️️ Computing effective POM ({}).", effectivePom);

		Properties properties = new Properties();
		properties.setProperty("output", effectivePom.toAbsolutePath().toString());

		InvocationRequest request = new DefaultInvocationRequest();
		request.setPomFile(fileSystem.resolve("pom.xml").toFile());
		request.addArg("help:effective-pom");
		request.setInputStream(InputStream.nullInputStream());
		request.setProperties(properties);

		executeOrThrow(request, "help:effective-pom", "Effective POM could not be computed.", LOG::debug);
	}

	@Override
	public boolean hasManagedDependencyIn(String groupId) {

		effectivePomLookup.get();

		try {

			var editor = new eu.maveniverse.domtrip.maven.PomEditor(eu.maveniverse.domtrip.Document.of(effectivePom));

			return editor.root()
					.path("dependencyManagement", "dependencies")
					.map(deps -> deps.childElements("dependency")
							.anyMatch(dep -> groupId.equals(dep.childText("groupId"))))
					.orElse(false);

		} catch (Exception e) {
			throw new RuntimeException("Could not parse effective POM at " + effectivePom, e);
		}
	}

	private void executeOrThrow(InvocationRequest request, String description, String userMessage,
			java.util.function.Consumer<String> liveHandler) {

		if (mavenExecutable == null) {
			throw new BuildSystemException("No Maven Wrapper (mvnw) found in " + fileSystem.getProjectRoot().toAbsolutePath()
				+ " or its parent directories, and no Maven installation found via MAVEN_HOME or PATH.");
		}

		request.setOffline(offline);

		var output = new ArrayList<String>();
		request.setOutputHandler(line -> {
			liveHandler.accept(line);
			output.add(line);
		});

		Invoker invoker = new DefaultInvoker();
		invoker.setMavenExecutable(mavenExecutable.toFile());

		try {

			var result = invoker.execute(request);

			if (result.getExecutionException() != null) {
				throw abort(description, result.getExitCode(), output, userMessage, result.getExecutionException());
			}

			if (result.getExitCode() != 0) {
				throw abort(description, result.getExitCode(), output, userMessage, null);
			}

		} catch (org.apache.maven.shared.invoker.MavenInvocationException e) {
			throw abort(description, -1, output, userMessage, e);
		}
	}

	private BuildSystemException abort(String description, int exitCode, List<String> output, String userMessage,
			Throwable cause) {

		var details = new StringBuilder("Maven invocation failed (").append(description);
		if (exitCode != 0) {
			details.append(", exit ").append(exitCode);
		}
		details.append(")\n");
		if (!output.isEmpty()) {
			details.append("\n--- Maven output ---\n").append(String.join("\n", output)).append('\n');
		}
		if (cause != null) {
			details.append("\n--- Cause ---\n");
			var sw = new java.io.StringWriter();
			cause.printStackTrace(new java.io.PrintWriter(sw));
			details.append(sw);
		}

		cache.writeInternal("error", details.toString());

		return new BuildSystemException(userMessage + " See " + cache.resolveInternal("error") + " for details.");
	}

	static Path detectMavenExecutable(Path projectRoot, Map<String, String> env) {

		// Environment variable names are case-insensitive on Windows (e.g. "Path")
		var environment = new TreeMap<String, String>(String.CASE_INSENSITIVE_ORDER);
		environment.putAll(env);

		String property = null; // configuration.getMavenExecutable();

		if (property != null) {
			return Path.of(property);
		}

		Path mvnw = findMavenWrapperIn(projectRoot);

		if (mvnw != null) {
			return mvnw;
		}

		var mavenHome = environment.get("MAVEN_HOME");

		if (mavenHome != null) {
			var candidate = findMavenIn(Path.of(mavenHome, "bin"));

			if (candidate != null) {
				return candidate;
			}
		}

		var path = environment.get("PATH");

		if (path != null) {
			for (var dir : path.split(File.pathSeparator)) {
				var candidate = findMavenIn(Path.of(dir));

				if (candidate != null) {
					return candidate;
				}
			}
		}

		return null;
	}

	private static Path findMavenIn(Path directory) {
		var name = System.getProperty("os.name").toLowerCase().contains("win") ?
				"mvn.cmd" : "mvn";
		var candidate = directory.resolve(name);

		return Files.isRegularFile(candidate) ? candidate : null;
	}

	private static Path findMavenWrapperIn(Path path) {

		Path mvnw = path.resolve("mvnw");

		if (Files.exists(mvnw)) {
			return mvnw;
		}

		var parent = path.toAbsolutePath().getParent();

		return parent == null ? null : findMavenWrapperIn(parent);
	}

	private static List<Dependency> parseDependencies(Path file) {

		Pattern pattern = Pattern.compile("(.*)(:compile|:runtime|:test)");

		try (BufferedReader reader = Files.newBufferedReader(file)) {

			// Skip header
			while (!"The following files have been resolved:".equals(reader.readLine())) {
				;
			}

			String line;
			List<Dependency> dependencies = new ArrayList<>();

			while ((line = reader.readLine()) != null && !line.isEmpty()) {

				Matcher matcher = pattern.matcher(line);

				if (matcher.find()) {
					dependencies.add(MavenDependency.of(matcher.group(0)));
				}
			}

			return dependencies;

		} catch (Exception e) {

			throw new RuntimeException(e);
		}
	}

	private static URL[] parseClasspath(Path file) {

		try {
			var fromFile = Files.readAllLines(file).stream()
					.flatMap(it -> Arrays.stream(it.split(":")));

			var compiledSources = Stream.concat(Stream.of("target/classes"), Stream.of("target/test-classes"));

			return Stream.concat(compiledSources, fromFile)
					.map(MavenBuildSystem::toUrl)
					.toArray(URL[]::new);

		} catch (Exception e) {
			throw new RuntimeException(e);
		}
	}

	private static URL toUrl(Path path) {
		return toUrl(path.toUri());
	}

	private static URL toUrl(String entry) {
		return toUrl(new File(entry).toURI());
	}

	private static URL toUrl(URI uri) {

		try {
			return uri.toURL();
		} catch (MalformedURLException e) {
			throw new IllegalStateException(e);
		}
	}

	record MavenDependency(String groupId, String artifactId, String packaging, String version, Scope scope)
			implements Dependency {

		public static MavenDependency of(String source) {

			var parts = source.trim().split(":");

			return new MavenDependency(parts[0], parts[1], parts[2], parts[3], Scope.of(parts[4]));
		}
	}

	/*
	 * (non-Javadoc)
	 * @see org.jmolecules.cli.build.BuildSystem#getScriptOperations()
	 */
	@Override
	public ScriptOperations getScriptOperations() {
		return updater;
	}
}
