package com.peluqueria.agenda.Service;

import com.peluqueria.agenda.Exception.ConflictoException;
import com.peluqueria.agenda.Exception.RecursoNoEncontradoException;
import com.peluqueria.agenda.Exception.ServicioNoDisponibleException;
import com.peluqueria.agenda.Security.TokenForwarder;
 
import com.peluqueria.agenda.dto.*;
import com.peluqueria.agenda.Model.Agenda;
import com.peluqueria.agenda.Repository.AgendaRepository;
 
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
 
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;
 
@Slf4j
@Service
@RequiredArgsConstructor
public class AgendaService {
 
    private final AgendaRepository repository;
    private final WebClient webClientDisponibilidad;
    private final WebClient webClientTipoServicio;
    private final WebClient webClientCliente;
    private final WebClient webClientNotificacion;
    private final SqsService sqsService;
 
    private AgendaResponseDTO mapToDTO(Agenda a) {
        return new AgendaResponseDTO(
            a.getIdAgenda(),
            a.getFecha(),
            a.getHoraInicio(),
            a.getIdTipoServicio(),
            a.getRutProfesional(),
            a.getRutCliente(),
            a.getEstadoCita()
            );
    }
 
    private boolean esCancelada(String estado) {
        return estado != null && estado.toLowerCase().startsWith("cancel");
    }
 
    // ── VALIDACIONES ─────────────────────────────────────────
    private void validarDisponibilidad(String rutProfesional, String fecha, String horaInicio) {
        // Las citas canceladas no cuentan como horario ocupado
        if (repository.existeCitaActiva(rutProfesional, fecha, horaInicio)) {
            throw new ConflictoException("El profesional ya tiene una reserva en ese horario");
        }
        Boolean disponible;
        try {
            disponible = webClientDisponibilidad.get()
                .uri("/api/disponibilidad/profesional/{rut}/disponible/{fecha}/{hora}",
                    rutProfesional, fecha, horaInicio)
                .headers(TokenForwarder.forward())
                .retrieve()
                .bodyToMono(Boolean.class)
                .block();
        } catch (WebClientResponseException e) {
            throw new ServicioNoDisponibleException(
                "Error al consultar disponibilidad: " + e.getStatusCode());
        } catch (Exception e) {
            throw new ServicioNoDisponibleException(
                "No se puede conectar con api Disponibilidad: " + e.getMessage());
        }
        if (!Boolean.TRUE.equals(disponible)) {
            throw new ConflictoException(
                "El profesional no tiene disponibilidad para la fecha y hora solicitadas.");
        }
    }
 
    private void validarTipoServicio(Long idTipoServicio) {
        try {
            webClientTipoServicio.get()
                    .uri("/api/tiposervicio/{id}", idTipoServicio)
                    .headers(TokenForwarder.forward())
                    .retrieve()
                    .bodyToMono(String.class)
                    .block();
            log.info(">>> Tipo de servicio {} validado correctamente", idTipoServicio);
 
        } catch (WebClientResponseException.NotFound e) {
            throw new RecursoNoEncontradoException(
                    "El tipo de servicio con id " + idTipoServicio + " no existe.");
        } catch (Exception e) {
            throw new ServicioNoDisponibleException(
                    "No se puede conectar con Tipo de Servicio: " + e.getMessage());
        }
    }
 
    private void validarCliente(String rutCliente) {
        try {
            webClientCliente.get()
                    .uri("/api/cliente/{rut}", rutCliente)
                    .headers(TokenForwarder.forward())
                    .retrieve()
                    .bodyToMono(String.class)
                    .block();
            log.info(">>> Cliente {} validado correctamente", rutCliente);
 
        } catch (WebClientResponseException.NotFound e) {
            throw new RecursoNoEncontradoException(
                    "El cliente con rut " + rutCliente + " no existe.");
        } catch (Exception e) {
            throw new ServicioNoDisponibleException(
                    "No se puede conectar con Cliente: " + e.getMessage());
        }
    }
 
    // ── CRUD ─────────────────────────────────────────
    private void notificar(String tipo, Agenda a) {
        try {
            webClientNotificacion.post()
                .uri("/api/notificacion")
                .headers(TokenForwarder.forward())
                .bodyValue(java.util.Map.of(
                    "tipoNotificacion", tipo,
                    "rutCliente", a.getRutCliente(),
                    "detalle", "Cita del " + a.getFecha() + " a las " + a.getHoraInicio() + "."))
                .retrieve()
                .toBodilessEntity()
                .block();
        } catch (Exception e) {
            log.warn(">>> No se pudo enviar la notificación ({}): {}", tipo, e.getMessage());
        }
    }
 
    public List<AgendaResponseDTO> obtenerTodas() {
        return repository.findAll().stream()
                .map(this::mapToDTO).collect(Collectors.toList());
    }
 
    public Optional<AgendaResponseDTO> obtenerPorId(Integer idAgenda) {
        return repository.findById(idAgenda).map(this::mapToDTO);
    }
 
    public List<AgendaResponseDTO> buscarPorProfesional(String rutProfesional) {
        return repository.findByRutProfesional(rutProfesional)
                .stream().map(this::mapToDTO).collect(Collectors.toList());
    }
 
    public List<AgendaResponseDTO> buscarPorCliente(String rutCliente) {
        return repository.findByRutCliente(rutCliente)
                .stream().map(this::mapToDTO).collect(Collectors.toList());
    }
 
    public List<AgendaResponseDTO> buscarPorFecha(String fecha) {
        return repository.findByFecha(fecha)
                .stream().map(this::mapToDTO).collect(Collectors.toList());
    }
 
    public AgendaResponseDTO guardar(AgendaRequestDTO dto) {
        validarDisponibilidad(dto.getRutProfesional(), dto.getFecha(), dto.getHoraInicio());
        validarTipoServicio(dto.getIdTipoServicio());
        validarCliente(dto.getRutCliente());
 
        Agenda agenda = new Agenda(
            null,
            dto.getFecha(),
            dto.getHoraInicio(),
            dto.getIdTipoServicio(),
            dto.getRutProfesional(),
            dto.getRutCliente(),
            dto.getEstadoCita()
        );
        Agenda guardada = repository.save(agenda);

        notificar("CONFIRMACION_RESERVA", guardada);
        enviarEventoSqs("CONFIRMACION_RESERVA", guardada);

         return mapToDTO(guardada);
    }
 
    public Optional<AgendaResponseDTO> actualizar(Integer idAgenda, AgendaRequestDTO dto) {
        return repository.findById(idAgenda).map(existente -> {
            boolean cancelando = esCancelada(dto.getEstadoCita());
            boolean reactivando = esCancelada(existente.getEstadoCita()) && !cancelando;
            boolean cancelandoAhora = cancelando
            && !esCancelada(existente.getEstadoCita());
 
            boolean cambioHorario = !Objects.equals(existente.getRutProfesional(), dto.getRutProfesional())
                || !Objects.equals(existente.getFecha(), dto.getFecha())
                || !Objects.equals(existente.getHoraInicio(), dto.getHoraInicio());
 
            // Si se cancela no se necesita el horario; si se reactiva hay que revalidarlo
            if ((cambioHorario || reactivando) && !cancelando) {
                validarDisponibilidad(dto.getRutProfesional(), dto.getFecha(), dto.getHoraInicio());
            }
            // Revalidar solo cuando cambian estos datos
            if (!Objects.equals(existente.getIdTipoServicio(), dto.getIdTipoServicio())) {
                validarTipoServicio(dto.getIdTipoServicio());
            }
            if (!Objects.equals(existente.getRutCliente(), dto.getRutCliente())) {
                validarCliente(dto.getRutCliente());
            }
 
            existente.setFecha(dto.getFecha());
            existente.setHoraInicio(dto.getHoraInicio());
            existente.setIdTipoServicio(dto.getIdTipoServicio());
            existente.setRutProfesional(dto.getRutProfesional());
            existente.setRutCliente(dto.getRutCliente());
            existente.setEstadoCita(dto.getEstadoCita());
            Agenda actualizada = repository.save(existente);
            if (cancelandoAhora) {
                notificar("CANCELACION", actualizada);
                enviarEventoSqs("CANCELACION", actualizada);
            }
            return mapToDTO(actualizada);
        });
    }
 
    public void eliminar(Integer idAgenda) {
        repository.deleteById(idAgenda);
    }
    private void enviarEventoSqs(String tipo, Agenda a) {
    sqsService.enviarMensaje(java.util.Map.of(
        "tipo", tipo,
        "idAgenda", a.getIdAgenda(),
        "rutCliente", a.getRutCliente(),
        "fecha", a.getFecha(),
        "horaInicio", a.getHoraInicio(),
        "estadoCita", a.getEstadoCita()
    ));
}

}


