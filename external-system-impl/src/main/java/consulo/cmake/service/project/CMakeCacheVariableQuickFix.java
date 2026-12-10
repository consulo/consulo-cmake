/*
 * Copyright 2013-2026 consulo.io
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package consulo.cmake.service.project;

import consulo.build.ui.issue.BuildIssueQuickFix;
import consulo.cmake.externalSystem.impl.CMakeConstants;
import consulo.cmake.setting.CMakeProjectSettings;
import consulo.cmake.setting.CMakeSettings;
import consulo.dataContext.DataProvider;
import consulo.externalSystem.importing.ImportSpecBuilder;
import consulo.externalSystem.service.project.ExternalSystemProjectRefresher;
import consulo.fileChooser.FileChooser;
import consulo.fileChooser.FileChooserDescriptor;
import consulo.fileChooser.FileChooserDescriptorFactory;
import consulo.localize.LocalizeValue;
import consulo.project.Project;

import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;

/**
 * Puts a cache variable into the settings of the linked project and reloads it. A switch is set to the value which
 * turns it on; a path is asked for first - a directory for a {@code _DIR}, a file or a directory for the rest.
 *
 * @author VISTALL
 * @since 2026-12-10
 */
public class CMakeCacheVariableQuickFix implements BuildIssueQuickFix {
    private final String myLinkedProjectPath;
    private final CMakeConfigureOutput.Suggestion mySuggestion;

    public CMakeCacheVariableQuickFix(String linkedProjectPath, CMakeConfigureOutput.Suggestion suggestion) {
        myLinkedProjectPath = linkedProjectPath;
        mySuggestion = suggestion;
    }

    public CMakeConfigureOutput.Suggestion getSuggestion() {
        return mySuggestion;
    }

    @Override
    public String getId() {
        return "cmake.cache.variable." + mySuggestion.name();
    }

    @Override
    public CompletableFuture<?> runQuickFix(Project project, DataProvider dataProvider) {
        if (mySuggestion.isSwitch()) {
            setAndReload(project, mySuggestion.value());
            return CompletableFuture.completedFuture(null);
        }

        FileChooserDescriptor descriptor = mySuggestion.name().endsWith("_DIR")
            ? FileChooserDescriptorFactory.createSingleFolderDescriptor()
            : FileChooserDescriptorFactory.createSingleFileOrFolderDescriptor();
        descriptor.withTitle(LocalizeValue.of(mySuggestion.name()));
        return project.getUIAccess()
            .giveAsync(() -> FileChooser.choosePath(descriptor, project, null))
            .thenCompose(future -> future)
            .thenAccept(path -> {
                if (path != null) {
                    setAndReload(project, path.toAbsolutePath().toString());
                }
            });
    }

    private void setAndReload(Project project, String value) {
        CMakeProjectSettings settings = CMakeSettings.getInstance(project).getLinkedProjectSettings(myLinkedProjectPath);
        if (settings == null) {
            return;
        }
        settings.getCacheVariables().put(mySuggestion.name(), value);
        ExternalSystemProjectRefresher.getInstance()
            .refreshProjects(new ImportSpecBuilder(project, CMakeConstants.SYSTEM_ID).forceWhenUptodate());
    }
}
