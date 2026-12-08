package org.zalava.modules.speech.tts.openai;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import org.zalava.api.ModuleConfigurationDescriptor;
import org.zalava.api.ModuleDescriptor;
import org.zalava.api.ProviderFactory;
import org.zalava.api.ZalavaModule;
import org.zalava.api.ZalavaServiceFactory;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** External Zalava module providing OpenAI-compatible streaming speech synthesis. */
public final class OpenAiSpeechSynthesisZalavaModule implements ZalavaModule {

  public static final String MODULE_ID = "zalava-module-speech-tts-openai";

  private static final String CONFIGURATION_SCHEMA_RESOURCE = "/module-configuration.json";
  private static final String MODULE_PROPERTIES_RESOURCE = "/module.properties";
  private static final String MODULE_VERSION_PROPERTY = "module.version";

  @Override
  public ModuleDescriptor descriptor() {
    return new ModuleDescriptor(
        MODULE_ID,
        version(),
        "OpenAI-Compatible Speech Synthesis",
        "Bounded streaming text-to-speech synthesis targeting OpenAI-compatible endpoints");
  }

  @Override
  public ModuleConfigurationDescriptor configuration() {
    try (InputStream input =
        OpenAiSpeechSynthesisZalavaModule.class.getResourceAsStream(
            CONFIGURATION_SCHEMA_RESOURCE)) {
      if (input == null) {
        throw new IllegalStateException("Missing module configuration schema");
      }
      Map<String, Object> schema = new JsonMapper().readValue(input, new TypeReference<>() {});
      return new ModuleConfigurationDescriptor(schema);
    } catch (IOException exception) {
      throw new IllegalStateException("Could not read module configuration schema", exception);
    }
  }

  @Override
  public List<ProviderFactory> providerFactories() {
    return List.of();
  }

  @Override
  public List<ZalavaServiceFactory<?>> serviceFactories() {
    return List.of(new OpenAiSpeechSynthesisFactory());
  }

  static String version() {
    Properties properties = new Properties();
    try (InputStream input =
        OpenAiSpeechSynthesisZalavaModule.class.getResourceAsStream(MODULE_PROPERTIES_RESOURCE)) {
      if (input == null) {
        throw new IllegalStateException("Missing module version metadata");
      }
      properties.load(input);
    } catch (IOException exception) {
      throw new IllegalStateException("Could not read module version metadata", exception);
    }
    return properties.getProperty(MODULE_VERSION_PROPERTY);
  }
}
