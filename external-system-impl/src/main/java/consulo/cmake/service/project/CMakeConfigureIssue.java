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

import consulo.build.ui.issue.BuildIssue;
import consulo.build.ui.issue.BuildIssueQuickFix;
import consulo.cmake.localize.CMakeLocalize;
import consulo.cmake.setting.CMakeConfigurable;
import consulo.dataContext.DataProvider;
import consulo.ide.setting.ShowSettingsUtil;
import consulo.localize.LocalizeValue;
import consulo.navigation.Navigatable;
import consulo.navigation.OpenFileDescriptorFactory;
import consulo.project.Project;
import consulo.util.lang.xml.XmlStringUtil;
import consulo.virtualFileSystem.LocalFileSystem;
import consulo.virtualFileSystem.VirtualFile;
import jakarta.annotation.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * A configure which failed for want of cache variables: each one cmake's output points at is a link which sets it.
 *
 * @author VISTALL
 * @since 2026-12-10
 */
public class CMakeConfigureIssue implements BuildIssue {
    private static final BuildIssueQuickFix OPEN_SETTINGS = new BuildIssueQuickFix() {
        @Override
        public String getId() {
            return "cmake.open.settings";
        }

        @Override
        public CompletableFuture<?> runQuickFix(Project project, DataProvider dataProvider) {
            return project.getUIAccess()
                .giveAsync(() -> ShowSettingsUtil.getInstance().showAndSelect(project, CMakeConfigurable.class))
                .thenCompose(future -> future);
        }
    };

    private final String myMessage;
    private final CMakeConfigureOutput.Result myResult;
    private final List<BuildIssueQuickFix> myQuickFixes = new ArrayList<>();

    public CMakeConfigureIssue(String linkedProjectPath, String message, CMakeConfigureOutput.Result result) {
        myMessage = message;
        myResult = result;
        for (CMakeConfigureOutput.Suggestion suggestion : result.suggestions()) {
            myQuickFixes.add(new CMakeCacheVariableQuickFix(linkedProjectPath, suggestion));
        }
        myQuickFixes.add(OPEN_SETTINGS);
    }

    @Override
    public LocalizeValue getTitle() {
        return CMakeLocalize.configureIssueTitle();
    }

    @Override
    public LocalizeValue getDescription() {
        StringBuilder switches = new StringBuilder();
        StringBuilder paths = new StringBuilder();
        for (BuildIssueQuickFix quickFix : myQuickFixes) {
            if (!(quickFix instanceof CMakeCacheVariableQuickFix variableQuickFix)) {
                continue;
            }
            CMakeConfigureOutput.Suggestion suggestion = variableQuickFix.getSuggestion();
            StringBuilder builder = suggestion.isSwitch() ? switches : paths;
            if (!builder.isEmpty()) {
                builder.append(", ");
            }
            String text = suggestion.isSwitch() ? suggestion.name() + "=" + suggestion.value() : suggestion.name();
            builder.append("<a href=\"").append(quickFix.getId()).append("\">").append(XmlStringUtil.escapeString(text)).append("</a>");
        }

        StringBuilder description = new StringBuilder(XmlStringUtil.escapeString(myMessage));
        if (!switches.isEmpty()) {
            description.append("<br>").append(CMakeLocalize.configureIssueSetVariable(switches.toString()).get());
        }
        if (!paths.isEmpty()) {
            description.append("<br>").append(CMakeLocalize.configureIssueAddVariable(paths.toString()).get());
        }
        description.append("<br><a href=\"").append(OPEN_SETTINGS.getId()).append("\">")
            .append(XmlStringUtil.escapeString(CMakeLocalize.configureIssueOpenSettings().get())).append("</a>");
        return LocalizeValue.of(description.toString());
    }

    @Override
    public List<BuildIssueQuickFix> getQuickFixes() {
        return myQuickFixes;
    }

    @Nullable
    @Override
    public Navigatable getNavigatable(Project project) {
        if (myResult.file() == null) {
            return null;
        }
        VirtualFile file = LocalFileSystem.getInstance().findFileByIoFile(myResult.file());
        if (file == null) {
            return null;
        }
        return OpenFileDescriptorFactory.getInstance(project).newBuilder(file).line(Math.max(0, myResult.line() - 1)).build();
    }
}
