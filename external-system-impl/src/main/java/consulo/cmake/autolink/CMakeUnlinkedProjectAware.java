package consulo.cmake.autolink;

import consulo.annotation.component.ExtensionImpl;
import consulo.cmake.externalSystem.impl.CMakeConstants;
import consulo.cmake.service.project.CMakeProjectPaths;
import consulo.cmake.setting.CMakeProjectSettings;
import consulo.cmake.setting.CMakeSettings;
import consulo.cmake.setting.CMakeSettingsListener;
import consulo.disposer.Disposable;
import consulo.externalSystem.autolink.ExternalSystemProjectLinkListener;
import consulo.externalSystem.autolink.ExternalSystemUnlinkedProjectAware;
import consulo.externalSystem.model.ExternalSystemDataKeys;
import consulo.externalSystem.model.ProjectSystemId;
import consulo.externalSystem.service.project.ExternalSystemProjectRefresher;
import consulo.externalSystem.util.ExternalSystemApiUtil;
import consulo.project.Project;
import consulo.virtualFileSystem.VirtualFile;
import org.jspecify.annotations.Nullable;

import java.util.Collection;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/**
 * Links the CMake project of a directory with a {@code CMakeLists.txt}. A project is linked by its directory; one imported
 * before is linked by its {@code CMakeLists.txt}, and is the project of the directory too.
 *
 * @author VISTALL
 * @since 2026-12-08
 */
@ExtensionImpl
public class CMakeUnlinkedProjectAware implements ExternalSystemUnlinkedProjectAware {
    @Override
    public ProjectSystemId getSystemId() {
        return CMakeConstants.SYSTEM_ID;
    }

    @Override
    public String[] buildFileExtensions() {
        return new String[]{"txt"};
    }

    @Override
    public boolean isBuildFile(Project project, VirtualFile buildFile) {
        return !buildFile.isDirectory() && CMakeConstants.CMAKE_LISTS_TXT.equals(buildFile.getName());
    }

    @Override
    public Set<String> getLinkedProjectsPaths(Project project) {
        Set<String> paths = new HashSet<>();
        for (CMakeProjectSettings settings : CMakeSettings.getInstance(project).getLinkedProjectsSettings()) {
            if (settings.getExternalProjectPath() != null) {
                paths.add(getDirectory(settings.getExternalProjectPath()));
            }
        }
        return paths;
    }

    @Override
    public boolean isLinkedProject(Project project, String externalProjectPath) {
        return findLinkedPath(project, externalProjectPath) != null;
    }

    @Override
    public void subscribe(Project project, ExternalSystemProjectLinkListener listener, Disposable parentDisposable) {
        project.getMessageBus().connect(parentDisposable).subscribe(CMakeSettingsListener.TOPIC, new CMakeSettingsListener() {
            @Override
            public void onProjectsLinked(Collection<CMakeProjectSettings> settings) {
                for (CMakeProjectSettings projectSettings : settings) {
                    listener.onProjectLinked(getDirectory(projectSettings.getExternalProjectPath()));
                }
            }

            @Override
            public void onProjectsUnlinked(Set<String> linkedProjectPaths) {
                for (String path : linkedProjectPaths) {
                    listener.onProjectUnlinked(getDirectory(path));
                }
            }
        });
    }

    @Override
    public CompletableFuture<?> linkAndLoadProjectAsync(Project project, String externalProjectPath) {
        project.putUserData(ExternalSystemDataKeys.NEWLY_IMPORTED_PROJECT, Boolean.TRUE);
        project.putUserData(ExternalSystemDataKeys.NEWLY_IMPORTED_SYSTEM_ID, CMakeConstants.SYSTEM_ID);

        CMakeProjectSettings settings = new CMakeProjectSettings();
        settings.setExternalProjectPath(ExternalSystemApiUtil.normalizePath(externalProjectPath));
        return ExternalSystemProjectRefresher.getInstance().linkProject(project, CMakeConstants.SYSTEM_ID, settings);
    }

    @Override
    public CompletableFuture<?> unlinkProject(Project project, String externalProjectPath) {
        String linkedPath = findLinkedPath(project, externalProjectPath);
        if (linkedPath != null) {
            CMakeSettings.getInstance(project).unlinkExternalProject(linkedPath);
        }
        return CompletableFuture.completedFuture(null);
    }

    private static @Nullable String findLinkedPath(Project project, String externalProjectPath) {
        String directory = getDirectory(externalProjectPath);
        for (CMakeProjectSettings settings : CMakeSettings.getInstance(project).getLinkedProjectsSettings()) {
            String linkedPath = settings.getExternalProjectPath();
            if (linkedPath != null && getDirectory(linkedPath).equals(directory)) {
                return linkedPath;
            }
        }
        return null;
    }

    private static String getDirectory(String externalProjectPath) {
        return ExternalSystemApiUtil.normalizePath(CMakeProjectPaths.getSourceDir(externalProjectPath).getPath());
    }
}
