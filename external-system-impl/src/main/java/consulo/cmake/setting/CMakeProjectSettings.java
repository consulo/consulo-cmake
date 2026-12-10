package consulo.cmake.setting;

import consulo.externalSystem.setting.ExternalProjectSettings;

import jakarta.annotation.Nullable;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * @author VISTALL
 */
public class CMakeProjectSettings extends ExternalProjectSettings {
    public static final String DEFAULT_BUILD_TYPE = "Debug";

    @Nullable
    private String myBuildDirectory;
    @Nullable
    private String myBuildType;
    private Map<String, String> myCacheVariables = new LinkedHashMap<>();

    @Nullable
    public String getBuildDirectory() {
        return myBuildDirectory;
    }

    public void setBuildDirectory(@Nullable String buildDirectory) {
        myBuildDirectory = buildDirectory;
    }

    @Nullable
    public String getBuildType() {
        return myBuildType;
    }

    public void setBuildType(@Nullable String buildType) {
        myBuildType = buildType;
    }

    /**
     * The cache variables given to {@code cmake} when it configures the project, each as {@code -DNAME=VALUE}.
     */
    public Map<String, String> getCacheVariables() {
        return myCacheVariables;
    }

    public void setCacheVariables(@Nullable Map<String, String> cacheVariables) {
        myCacheVariables = cacheVariables == null ? new LinkedHashMap<>() : new LinkedHashMap<>(cacheVariables);
    }

    public String getBuildTypeOrDefault() {
        String buildType = myBuildType;
        return buildType == null || buildType.isBlank() ? DEFAULT_BUILD_TYPE : buildType;
    }

    @Override
    public CMakeProjectSettings clone() {
        CMakeProjectSettings clone = new CMakeProjectSettings();
        copyTo(clone);
        clone.myBuildDirectory = myBuildDirectory;
        clone.myBuildType = myBuildType;
        clone.myCacheVariables = new LinkedHashMap<>(myCacheVariables);
        return clone;
    }
}
