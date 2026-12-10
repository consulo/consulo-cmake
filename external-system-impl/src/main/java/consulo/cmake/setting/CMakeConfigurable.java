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
package consulo.cmake.setting;

import consulo.annotation.component.ExtensionImpl;
import consulo.cmake.externalSystem.impl.CMakeConstants;
import consulo.configurable.ProjectConfigurable;
import consulo.configurable.StandardConfigurableIds;
import consulo.externalSystem.service.setting.AbstractExternalSystemConfigurable;
import consulo.project.Project;
import jakarta.inject.Inject;

/**
 * The CMake page of the settings: the linked CMake projects, each with its build directory, build type and cache
 * variables. A project is linked by opening its directory, so the settings are the only place to change them.
 *
 * @author VISTALL
 * @since 2026-12-10
 */
@ExtensionImpl
public class CMakeConfigurable extends AbstractExternalSystemConfigurable<CMakeProjectSettings, CMakeSettingsListener, CMakeSettings>
    implements ProjectConfigurable {
    @Inject
    public CMakeConfigurable(Project project) {
        super(project, CMakeConstants.SYSTEM_ID);
    }

    @Override
    public String getId() {
        return "execution.cmake";
    }

    @Override
    public String getParentId() {
        return StandardConfigurableIds.EXECUTION_GROUP;
    }
}
