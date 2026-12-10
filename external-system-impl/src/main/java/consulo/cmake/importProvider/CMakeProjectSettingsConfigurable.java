package consulo.cmake.importProvider;

import consulo.cmake.localize.CMakeLocalize;
import consulo.cmake.setting.CMakeProjectSettings;
import consulo.configurable.ConfigurationException;
import consulo.disposer.Disposable;
import consulo.externalSystem.service.setting.AbstractExternalProjectSettingsConfigurable;
import consulo.externalSystem.service.setting.ExternalSystemSettingsPlace;
import consulo.fileChooser.FileChooserDescriptorFactory;
import consulo.fileChooser.FileChooserTextBoxBuilder;
import consulo.localize.LocalizeValue;
import consulo.platform.base.icon.PlatformIconGroup;
import consulo.platform.base.localize.CommonLocalize;
import consulo.ui.ComboBox;
import consulo.ui.Component;
import consulo.ui.Label;
import consulo.ui.Table;
import consulo.ui.TableItemEditor;
import consulo.ui.TextBox;
import consulo.ui.ValueComponent;
import consulo.ui.annotation.RequiredUIAccess;
import consulo.ui.ex.action.ActionGroup;
import consulo.ui.ex.action.ActionManager;
import consulo.ui.ex.action.ActionToolbar;
import consulo.ui.ex.action.AnActionEvent;
import consulo.ui.ex.action.DumbAwareAction;
import consulo.ui.ex.action.LegacyDumbAwareAction;
import consulo.ui.layout.DockLayout;
import consulo.ui.layout.ScrollableLayout;
import consulo.ui.model.FlatDataModel;
import consulo.ui.model.MutableFlatDataModel;
import consulo.ui.util.FormBuilder;
import org.jspecify.annotations.Nullable;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.function.Function;

/**
 * @author VISTALL
 */
public class CMakeProjectSettingsConfigurable extends AbstractExternalProjectSettingsConfigurable<CMakeProjectSettings> {
    private static final List<String> BUILD_TYPES = List.of("Debug", "Release", "RelWithDebInfo", "MinSizeRel");

    private FileChooserTextBoxBuilder.@Nullable Controller myBuildDirectoryBox;
    private @Nullable ComboBox<String> myBuildTypeBox;
    private @Nullable MutableFlatDataModel<CacheVariable> myCacheVariablesModel;

    /**
     * A row of the cache variables table, edited in place until the settings are applied.
     */
    private static final class CacheVariable {
        private String myName;
        private String myValue;

        private CacheVariable(String name, String value) {
            myName = name;
            myValue = value;
        }
    }

    public CMakeProjectSettingsConfigurable(CMakeProjectSettings settings, ExternalSystemSettingsPlace place) {
        super(settings, place);
    }

    @Override
    @RequiredUIAccess
    protected Component createExtraUIComponent(Disposable uiDisposable) {
        FileChooserTextBoxBuilder.Controller buildDirectoryBox = FileChooserTextBoxBuilder.create(null)
            .uiDisposable(uiDisposable)
            .dialogTitle(CMakeLocalize.buildDirectoryDialogTitle())
            .dialogDescription(CMakeLocalize.buildDirectoryDialogDescription())
            .fileChooserDescriptor(FileChooserDescriptorFactory.createSingleFolderDescriptor())
            .build();
        myBuildDirectoryBox = buildDirectoryBox;

        buildDirectoryBox.setValue(getBuildDirectoryOrDefault());

        ComboBox<String> buildTypeBox = ComboBox.create(BUILD_TYPES);
        buildTypeBox.setValue(getSettings().getBuildTypeOrDefault());
        myBuildTypeBox = buildTypeBox;

        DockLayout root = DockLayout.create();
        root.top(FormBuilder.create()
            .addLabeled(CMakeLocalize.buildDirectoryLabel(), buildDirectoryBox.getComponent())
            .addLabeled(CMakeLocalize.buildTypeLabel(), buildTypeBox)
            .build());
        root.center(createCacheVariablesComponent());
        return root;
    }

    @RequiredUIAccess
    private Component createCacheVariablesComponent() {
        List<CacheVariable> rows = new ArrayList<>();
        getSettings().getCacheVariables().forEach((name, value) -> rows.add(new CacheVariable(name, value)));

        MutableFlatDataModel<CacheVariable> model = FlatDataModel.of(rows);
        myCacheVariablesModel = model;

        Table<CacheVariable> table = Table.create(model);
        addTextColumn(table, model, CMakeLocalize.cacheVariablesNameColumn(), v -> v.myName, (v, text) -> v.myName = text);
        addTextColumn(table, model, CMakeLocalize.cacheVariablesValueColumn(), v -> v.myValue, (v, text) -> v.myValue = text);

        DumbAwareAction addAction = new DumbAwareAction(CommonLocalize.buttonAdd(), LocalizeValue.empty(), PlatformIconGroup.generalAdd()) {
            @RequiredUIAccess
            @Override
            public void actionPerformed(AnActionEvent e) {
                CacheVariable variable = new CacheVariable("", "");
                model.add(variable);
                table.select(variable);
            }
        };
        LegacyDumbAwareAction removeAction = new LegacyDumbAwareAction(CommonLocalize.buttonRemove(), LocalizeValue.empty(), PlatformIconGroup.generalRemove()) {
            @RequiredUIAccess
            @Override
            public void actionPerformed(AnActionEvent e) {
                CacheVariable variable = table.getSelectedItem();
                if (variable != null) {
                    model.remove(variable);
                }
            }

            @RequiredUIAccess
            @Override
            public void update(AnActionEvent e) {
                e.getPresentation().setEnabled(table.getSelectedItem() != null);
            }
        };

        ActionToolbar toolbar = ActionManager.getInstance()
            .createActionToolbar("CMakeCacheVariables", ActionGroup.newImmutableBuilder().add(addAction).add(removeAction).build(), true);
        toolbar.setTargetUIComponent(table);

        DockLayout tableLayout = DockLayout.create();
        tableLayout.top(toolbar.getUIComponent());
        tableLayout.center(ScrollableLayout.create(table));

        DockLayout layout = DockLayout.create();
        layout.top(Label.create(CMakeLocalize.cacheVariablesLabel()));
        layout.center(tableLayout);
        return layout;
    }

    private static void addTextColumn(Table<CacheVariable> table,
                                      MutableFlatDataModel<CacheVariable> model,
                                      LocalizeValue header,
                                      Function<CacheVariable, String> getter,
                                      BiConsumer<CacheVariable, String> setter) {
        table.addColumn(header, getter).setEditor(new TableItemEditor<>() {
            @RequiredUIAccess
            @Override
            public ValueComponent<String> createComponent(CacheVariable variable) {
                return TextBox.create(getter.apply(variable));
            }

            @RequiredUIAccess
            @Override
            public void commit(CacheVariable variable, @Nullable String value) {
                setter.accept(variable, value == null ? "" : value.trim());
                model.update(variable);
            }
        });
    }

    /**
     * The variables of the table, the rows without a name left out and a later row of a name winning.
     */
    private Map<String, String> getTableCacheVariables() {
        Map<String, String> variables = new LinkedHashMap<>();
        MutableFlatDataModel<CacheVariable> model = myCacheVariablesModel;
        if (model == null) {
            return getSettings().getCacheVariables();
        }
        for (int i = 0; i < model.getSize(); i++) {
            CacheVariable variable = model.get(i);
            if (!variable.myName.isEmpty()) {
                variables.put(variable.myName, variable.myValue);
            }
        }
        return variables;
    }

    private String getBuildDirectoryOrDefault() {
        CMakeProjectSettings settings = getSettings();

        String buildDirectory = settings.getBuildDirectory();
        if (buildDirectory != null) {
            return buildDirectory;
        }

        String projectPath = settings.getExternalProjectPath();
        if (projectPath == null) {
            return "";
        }

        File file = new File(projectPath);
        return (file.isDirectory() ? file.getAbsolutePath() : file.getParent()) + "/build";
    }

    @Override
    @RequiredUIAccess
    protected boolean isExtraModified() {
        String current = myBuildDirectoryBox == null ? null : myBuildDirectoryBox.getValue().trim();
        String buildType = myBuildTypeBox == null ? null : myBuildTypeBox.getValue();
        return !Objects.equals(current, getSettings().getBuildDirectory())
            || buildType != null && !buildType.equals(getSettings().getBuildTypeOrDefault())
            || !getTableCacheVariables().equals(getSettings().getCacheVariables());
    }

    @Override
    @RequiredUIAccess
    protected void applyExtra() throws ConfigurationException {
        if (myBuildDirectoryBox == null) {
            return;
        }

        String buildDirectory = myBuildDirectoryBox.getValue().trim();
        if (buildDirectory.isEmpty()) {
            throw new ConfigurationException(CMakeLocalize.buildDirectoryRequired());
        }

        getSettings().setBuildDirectory(buildDirectory);

        String buildType = myBuildTypeBox == null ? null : myBuildTypeBox.getValue();
        if (buildType != null) {
            getSettings().setBuildType(buildType);
        }

        getSettings().setCacheVariables(getTableCacheVariables());
    }
}
