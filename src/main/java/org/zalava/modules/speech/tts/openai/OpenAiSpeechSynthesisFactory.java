package org.zalava.modules.speech.tts.openai;

import org.zalava.api.ZalavaServiceContract;
import org.zalava.api.ZalavaServiceDescriptor;
import org.zalava.api.ZalavaServiceFactory;
import org.zalava.api.ZalavaServiceFactoryContext;
import org.zalava.api.extensions.speech.SpeechSynthesis;

/** Factory creating the OpenAI-compatible {@link SpeechSynthesis} service. */
public final class OpenAiSpeechSynthesisFactory implements ZalavaServiceFactory<SpeechSynthesis> {

  @Override
  public ZalavaServiceDescriptor descriptor() {
    return new ZalavaServiceDescriptor(
        SpeechSynthesis.CONTRACT.serviceId(),
        OpenAiSpeechSynthesisZalavaModule.MODULE_ID,
        SpeechSynthesis.CONTRACT.contractVersion());
  }

  @Override
  public ZalavaServiceContract<SpeechSynthesis> contract() {
    return SpeechSynthesis.CONTRACT;
  }

  @Override
  public SpeechSynthesis create(ZalavaServiceFactoryContext context) {
    OpenAiSpeechSynthesisConfiguration configuration =
        OpenAiSpeechSynthesisConfiguration.from(context);
    return new OpenAiSpeechSynthesis(configuration);
  }
}
