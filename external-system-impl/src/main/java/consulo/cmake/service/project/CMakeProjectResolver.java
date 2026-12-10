package consulo.cmake.service.project;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import consulo.cmake.externalSystem.impl.CMakeConstants;
import consulo.cmake.externalSystem.model.CMakeCompileData;
import consulo.cmake.localize.CMakeLocalize;
import consulo.cmake.service.process.CMakeCommand;
import consulo.cmake.service.process.CMakeProcessRunner;
import consulo.cmake.setting.CMakeExecutionSettings;
import consulo.cmake.setting.CMakeProjectSettings;
import consulo.externalSystem.model.DataNode;
import consulo.externalSystem.model.ProjectKeys;
import consulo.externalSystem.model.project.ContentRootData;
import consulo.externalSystem.model.project.LibraryData;
import consulo.externalSystem.model.project.LibraryDependencyData;
import consulo.externalSystem.model.project.LibraryLevel;
import consulo.externalSystem.model.project.LibraryPathType;
import consulo.externalSystem.model.project.ModuleData;
import consulo.externalSystem.model.task.TaskData;
import consulo.externalSystem.model.task.ExternalSystemTaskId;
import consulo.externalSystem.model.task.ExternalSystemTaskNotificationEvent;
import consulo.externalSystem.model.task.ExternalSystemTaskNotificationListener;
import consulo.externalSystem.issue.BuildIssueException;
import consulo.externalSystem.rt.model.ExternalSystemException;
import consulo.externalSystem.rt.model.ExternalSystemSourceType;
import consulo.externalSystem.service.project.ExternalSystemProjectResolver;
import consulo.externalSystem.service.project.ProjectData;
import consulo.externalSystem.util.ExternalSystemApiUtil;
import consulo.process.ExecutionException;
import consulo.process.cmd.GeneralCommandLine;

import consulo.util.io.FileUtil;
import jakarta.annotation.Nullable;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Resolves CMake project structure using the CMake File API (cmake-file-api(7)).
 *
 * @author VISTALL
 */
public class CMakeProjectResolver implements ExternalSystemProjectResolver<CMakeExecutionSettings> {
    // a call at the start of a line, so a "project()" in a comment is not taken for one
    private static final Pattern PROJECT_NAME_PATTERN = Pattern.compile("^\\s*project\\s*\\(\\s*([\\w.+-]+)", Pattern.CASE_INSENSITIVE | Pattern.MULTILINE);
    private static final Set<String> SKIP_TARGET_TYPES = Set.of("UTILITY", "INTERFACE_LIBRARY");

    private final CMakeProcessRunner myRunner = new CMakeProcessRunner();

    @Nullable
    @Override
    public DataNode<ProjectData> resolveProjectInfo(ExternalSystemTaskId id,
                                                    String projectPath,
                                                    boolean isPreviewMode,
                                                    @Nullable CMakeExecutionSettings settings,
                                                    ExternalSystemTaskNotificationListener listener)
        throws ExternalSystemException, IllegalArgumentException, IllegalStateException {
        // the platform does not start the task for the listeners: without it the Sync view drops the output and the failure
        listener.onStart(id);

        File sourceDir = CMakeProjectPaths.getSourceDir(projectPath);
        File buildDir = CMakeProjectPaths.getBuildDir(sourceDir, settings != null ? settings.getBuildDirectory() : null);

        File cmakeListsFile = new File(sourceDir, CMakeConstants.CMAKE_LISTS_TXT);
        if (!cmakeListsFile.exists()) {
            throw new IllegalArgumentException(CMakeLocalize.errorNoCmakeLists(sourceDir.getAbsolutePath()).get());
        }

        notify(listener, id, CMakeLocalize.statusWritingQuery().get());
        writeQueryFile(buildDir);

        if (!isPreviewMode) {
            notify(listener, id, CMakeLocalize.statusConfiguring().get());
            runCMake(sourceDir, buildDir, projectPath, getBuildType(settings), settings != null ? settings.getCacheVariables() : Map.of(), listener, id);
        }

        notify(listener, id, CMakeLocalize.statusReadingStructure().get());
        File replyDir = CMakeFileApi.getReplyDir(buildDir);
        if (!replyDir.exists()) {
            return fallbackResolve(sourceDir, cmakeListsFile, projectPath);
        }

        return parseFileApiReply(sourceDir, buildDir, replyDir, projectPath, getBuildType(settings));
    }

    private static String getBuildType(@Nullable CMakeExecutionSettings settings) {
        return settings != null ? settings.getBuildType() : CMakeProjectSettings.DEFAULT_BUILD_TYPE;
    }

    // -------------------------------------------------------------------------
    // File API query
    // -------------------------------------------------------------------------

    private static void writeQueryFile(File buildDir) throws ExternalSystemException {
        try {
            CMakeFileApi.writeQueryFiles(buildDir);
        }
        catch (IOException e) {
            throw new ExternalSystemException(CMakeLocalize.errorFailedWriteQuery(e.getMessage()).get());
        }
    }

    // -------------------------------------------------------------------------
    // cmake invocation
    // -------------------------------------------------------------------------

    private void runCMake(File sourceDir,
                          File buildDir,
                          String linkedProjectPath,
                          String buildType,
                          Map<String, String> cacheVariables,
                          ExternalSystemTaskNotificationListener listener,
                          ExternalSystemTaskId id) throws ExternalSystemException {
        try {
            Files.createDirectories(buildDir.toPath());
        }
        catch (IOException e) {
            throw new ExternalSystemException(CMakeLocalize.errorCannotCreateBuildDir(e.getMessage()).get());
        }

        GeneralCommandLine commandLine = CMakeCommand.configure(sourceDir, buildDir, buildType, cacheVariables);

        // kept to read what cmake asks for, should it fail
        StringBuilder output = new StringBuilder();
        int exitCode;
        try {
            exitCode = myRunner.run(commandLine, (text, stdout) -> {
                output.append(text);
                listener.onTaskOutput(id, text, stdout);
            }, () -> false);
        }
        catch (ExecutionException e) {
            throw new ExternalSystemException(CMakeLocalize.errorFailedRunCmake(e.getMessage()).get());
        }
        if (exitCode == CMakeProcessRunner.CANCELLED_EXIT_CODE) {
            throw new ExternalSystemException(CMakeLocalize.errorCmakeCancelled().get());
        }
        if (exitCode != 0) {
            String message = CMakeLocalize.errorCmakeExitCode(exitCode).get();
            CMakeConfigureOutput.Result result = CMakeConfigureOutput.read(output.toString(), sourceDir, cacheVariables);
            if (!result.suggestions().isEmpty()) {
                throw new BuildIssueException(new CMakeConfigureIssue(linkedProjectPath, message, result));
            }
            throw new ExternalSystemException(message);
        }
    }

    // -------------------------------------------------------------------------
    // CMake File API reply parsing
    // -------------------------------------------------------------------------

    private static DataNode<ProjectData> parseFileApiReply(File sourceDir, File buildDir, File replyDir, String linkedProjectPath, String buildType)
        throws ExternalSystemException {
        Gson gson = new Gson();

        File indexFile = CMakeFileApi.findLatestIndex(replyDir);
        if (indexFile == null) {
            return fallbackResolve(sourceDir, new File(sourceDir, CMakeConstants.CMAKE_LISTS_TXT), linkedProjectPath);
        }

        JsonObject index = readJson(gson, indexFile);

        String codemodelFile = CMakeFileApi.findObjectJsonFile(index, CMakeFileApi.CODEMODEL_KIND);
        if (codemodelFile == null) {
            return fallbackResolve(sourceDir, new File(sourceDir, CMakeConstants.CMAKE_LISTS_TXT), linkedProjectPath);
        }

        JsonObject codemodel = readJson(gson, new File(replyDir, codemodelFile));

        String toolchainsFile = CMakeFileApi.findObjectJsonFile(index, CMakeFileApi.TOOLCHAINS_KIND);
        CMakeToolchains toolchains = toolchainsFile == null ? CMakeToolchains.EMPTY : CMakeToolchains.read(readJson(gson, new File(replyDir, toolchainsFile)));

        String projectName = null;
        JsonArray configurations = codemodel.getAsJsonArray("configurations");
        JsonObject configuration = selectConfiguration(configurations, buildType);
        if (configuration != null) {
            JsonArray projects = configuration.getAsJsonArray("projects");
            if (projects != null && !projects.isEmpty()) {
                projectName = getStr(projects.get(0).getAsJsonObject(), "name");
            }
        }
        if (projectName == null || projectName.isBlank()) {
            projectName = sourceDir.getName();
        }

        String sourcePath = sourceDir.getAbsolutePath();

        ProjectData projectData = new ProjectData(CMakeConstants.SYSTEM_ID, projectName, sourcePath, linkedProjectPath);
        DataNode<ProjectData> projectNode = new DataNode<>(ProjectKeys.PROJECT, projectData, null);

        // Always-available build/clean tasks
        projectNode.createChild(ProjectKeys.TASK,
            new TaskData(CMakeConstants.SYSTEM_ID, "build", linkedProjectPath, CMakeLocalize.taskBuildAll().get()));
        projectNode.createChild(ProjectKeys.TASK,
            new TaskData(CMakeConstants.SYSTEM_ID, "clean", linkedProjectPath, CMakeLocalize.taskClean().get()));

        DataNode<ModuleData> rootNode = createRootModule(projectNode, projectName, sourcePath, linkedProjectPath);
        Set<String> sourceRoots = new LinkedHashSet<>();
        if (configuration != null) {
            JsonArray targets = configuration.getAsJsonArray("targets");
            if (targets != null) {
                for (JsonElement targetEl : targets) {
                    String targetJsonFile = getStr(targetEl.getAsJsonObject(), "jsonFile");
                    if (targetJsonFile == null) continue;
                    parseTarget(gson, new File(replyDir, targetJsonFile), sourcePath, buildDir.getAbsolutePath(),
                        projectNode, rootNode, linkedProjectPath, sourceRoots, toolchains);
                }
            }
        }

        ContentRootData contentRoot = new ContentRootData(CMakeConstants.SYSTEM_ID, sourcePath);
        for (String dir : sourceRoots) {
            contentRoot.storePath(ExternalSystemSourceType.SOURCE, dir);
        }
        if (sourceRoots.isEmpty()) {
            contentRoot.storePath(ExternalSystemSourceType.SOURCE, sourcePath);
        }
        rootNode.createChild(ProjectKeys.CONTENT_ROOT, contentRoot);

        addHeaderSearchPathsLibrary(projectNode, rootNode, projectName, sourcePath);

        return projectNode;
    }

    /**
     * The include directories outside the project - the compiler's own, where the standard library headers are, and
     * those of the dependencies - become the sources of a library of the module, so they are indexed and listed under
     * the external libraries.
     */
    private static void addHeaderSearchPathsLibrary(DataNode<ProjectData> projectNode, DataNode<ModuleData> rootNode,
                                                    String projectName, String sourcePath) {
        LibraryData library = new LibraryData(CMakeConstants.SYSTEM_ID, "Header Search Paths (" + projectName + ")");
        boolean empty = true;
        for (DataNode<CMakeCompileData> node : ExternalSystemApiUtil.findAll(rootNode, CMakeCompileData.KEY)) {
            CMakeCompileData compileData = node.getData();
            List<String> includePaths = new ArrayList<>(compileData.getIncludePaths());
            includePaths.addAll(compileData.getSystemIncludePaths());
            for (String includePath : includePaths) {
                if (!FileUtil.isAncestor(sourcePath, includePath, false)) {
                    // headers are what a C/C++ library is compiled against; the project view lists only these roots
                    library.addPath(LibraryPathType.BINARY, includePath);
                    library.addPath(LibraryPathType.SOURCE, includePath);
                    empty = false;
                }
            }
        }
        if (empty) {
            return;
        }

        // a project library is imported before the dependencies on it, and its roots are updated on every refresh
        projectNode.createChild(ProjectKeys.LIBRARY, library);
        rootNode.createChild(ProjectKeys.LIBRARY_DEPENDENCY, new LibraryDependencyData(rootNode.getData(), library, LibraryLevel.PROJECT));
    }

    private static DataNode<ModuleData> createRootModule(DataNode<ProjectData> projectNode, String projectName,
                                                         String sourcePath, String linkedProjectPath) {
        ModuleData rootData = new ModuleData(projectName, CMakeConstants.SYSTEM_ID, projectName, sourcePath, linkedProjectPath);
        return projectNode.createChild(ProjectKeys.MODULE, rootData);
    }

    private static void parseTarget(Gson gson, File targetFile, String sourcePath, String buildPath,
                                    DataNode<ProjectData> projectNode, DataNode<ModuleData> rootNode, String linkedProjectPath,
                                    Set<String> sourceRoots, CMakeToolchains toolchains)
        throws ExternalSystemException {
        if (!targetFile.exists()) return;

        JsonObject target = readJson(gson, targetFile);
        String name = getStr(target, "name");
        String type = getStr(target, "type");
        if (name == null || type == null || SKIP_TARGET_TYPES.contains(type)) {
            return;
        }

        rootNode.createChild(CMakeTargetData.KEY, new CMakeTargetData(name, type, findArtifact(target, buildPath), buildPath));

        JsonArray sources = target.getAsJsonArray("sources");
        if (sources != null) {
            for (JsonElement srcEl : sources) {
                String path = getStr(srcEl.getAsJsonObject(), "path");
                if (path != null) {
                    File srcFile = resolveRelative(path, sourcePath, buildPath);
                    if (srcFile != null && srcFile.getParentFile() != null) {
                        addSourceRoot(sourceRoots, sourcePath, srcFile.getParentFile());
                    }
                }
            }
        }

        JsonArray compileGroups = target.getAsJsonArray("compileGroups");
        if (compileGroups != null) {
            for (JsonElement cgEl : compileGroups) {
                CMakeCompileGroup group = CMakeCompileGroup.read(cgEl.getAsJsonObject(), toolchains);
                if (group == null) {
                    continue;
                }

                for (String includePath : group.includePaths()) {
                    addSourceRoot(sourceRoots, sourcePath, new File(includePath));
                }
                for (String includePath : group.systemIncludePaths()) {
                    addSourceRoot(sourceRoots, sourcePath, new File(includePath));
                }

                rootNode.createChild(CMakeCompileData.KEY, new CMakeCompileData(name,
                    group.language(),
                    group.includePaths(),
                    group.systemIncludePaths(),
                    group.defines(),
                    group.standard(),
                    group.compilerTarget()));
            }
        }

        projectNode.createChild(ProjectKeys.TASK,
            new TaskData(CMakeConstants.SYSTEM_ID, name, linkedProjectPath, CMakeLocalize.taskBuildTarget(name).get()));
    }

    private static void addSourceRoot(Set<String> sourceRoots, String sourcePath, File directory) {
        String path = directory.getAbsolutePath();
        if (FileUtil.isAncestor(sourcePath, path, false)) {
            sourceRoots.add(path);
        }
    }

    @Nullable
    private static JsonObject selectConfiguration(@Nullable JsonArray configurations, String buildType) {
        if (configurations == null || configurations.isEmpty()) {
            return null;
        }
        for (JsonElement element : configurations) {
            JsonObject configuration = element.getAsJsonObject();
            if (buildType.equalsIgnoreCase(getStr(configuration, "name"))) {
                return configuration;
            }
        }
        return configurations.get(0).getAsJsonObject();
    }

    @Nullable
    private static String findArtifact(JsonObject target, String buildPath) {
        JsonArray artifacts = target.getAsJsonArray("artifacts");
        if (artifacts == null || artifacts.isEmpty()) {
            return null;
        }
        String path = getStr(artifacts.get(0).getAsJsonObject(), "path");
        if (path == null) {
            return null;
        }
        File file = new File(path);
        return (file.isAbsolute() ? file : new File(buildPath, path)).getAbsolutePath();
    }

    // -------------------------------------------------------------------------
    // Fallback
    // -------------------------------------------------------------------------

    private static DataNode<ProjectData> fallbackResolve(File sourceDir, File cmakeListsFile, String linkedProjectPath) {
        String projectName = extractProjectName(cmakeListsFile);
        if (projectName == null) projectName = sourceDir.getName();
        String sourcePath = sourceDir.getAbsolutePath();

        ProjectData projectData = new ProjectData(CMakeConstants.SYSTEM_ID, projectName, sourcePath, linkedProjectPath);
        DataNode<ProjectData> projectNode = new DataNode<>(ProjectKeys.PROJECT, projectData, null);

        DataNode<ModuleData> rootNode = createRootModule(projectNode, projectName, sourcePath, linkedProjectPath);
        rootNode.createChild(ProjectKeys.CONTENT_ROOT, new ContentRootData(CMakeConstants.SYSTEM_ID, sourcePath));

        projectNode.createChild(ProjectKeys.TASK,
            new TaskData(CMakeConstants.SYSTEM_ID, "build", linkedProjectPath, CMakeLocalize.taskBuildAll().get()));
        projectNode.createChild(ProjectKeys.TASK,
            new TaskData(CMakeConstants.SYSTEM_ID, "clean", linkedProjectPath, CMakeLocalize.taskClean().get()));

        return projectNode;
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    @Nullable
    static String extractProjectName(File cmakeListsFile) {
        try {
            String content = Files.readString(cmakeListsFile.toPath());
            Matcher matcher = PROJECT_NAME_PATTERN.matcher(content);
            if (matcher.find()) return matcher.group(1);
        }
        catch (IOException ignored) {
        }
        return null;
    }

    private static JsonObject readJson(Gson gson, File file) throws ExternalSystemException {
        try {
            JsonObject json = CMakeFileApi.readJson(gson, file);
            if (json == null) {
                throw new IOException("empty");
            }
            return json;
        }
        catch (IOException e) {
            throw new ExternalSystemException(CMakeLocalize.errorFailedReadFile(file.getName(), e.getMessage()).get());
        }
    }

    @Nullable
    private static String getStr(JsonObject obj, String key) {
        return CMakeFileApi.getString(obj, key);
    }

    @Nullable
    private static File resolveRelative(String path, String sourceDir, String buildDir) {
        File f = new File(path);
        if (f.isAbsolute()) return f;
        File fromSource = new File(sourceDir, path);
        if (fromSource.exists()) return fromSource;
        File fromBuild = new File(buildDir, path);
        if (fromBuild.exists()) return fromBuild;
        return fromSource;
    }

    private static void notify(ExternalSystemTaskNotificationListener listener, ExternalSystemTaskId id, String message) {
        listener.onStatusChange(new ExternalSystemTaskNotificationEvent(id, message));
    }

    @Override
    public boolean cancelTask(ExternalSystemTaskId taskId, ExternalSystemTaskNotificationListener listener) {
        myRunner.cancel();
        return true;
    }
}
