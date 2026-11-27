
package com.peluqueria.agenda.Service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.SendMessageRequest;
import software.amazon.awssdk.services.sqs.model.SendMessageResponse;

import java.util.Map;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

@Slf4j
@Service
@RequiredArgsConstructor
public class SqsService {

    private final SqsClient sqsClient;
    private final ObjectMapper objectMapper;

    @Value("${aws.sqs.queue-url}")
    private String queueUrl;

    public void enviarMensaje(Map<String, Object> mensaje) {
        try {
            String mensajeJson = objectMapper.writeValueAsString(mensaje);

            SendMessageRequest request = SendMessageRequest.builder()
                    .queueUrl(queueUrl)
                    .messageBody(mensajeJson)
                    .build();

            SendMessageResponse response = sqsClient.sendMessage(request);

            log.info("Mensaje enviado a SQS correctamente. ID: {}",
                    response.messageId());

        } catch (JsonProcessingException e) {
            log.error("Error al convertir el mensaje a JSON: {}",
                    e.getMessage());

        } catch (Exception e) {
            log.error("Error al enviar mensaje a SQS: {}",
                    e.getMessage());
        }
    }
}
