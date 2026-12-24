package team.upao.dev.websocket.dto;

/** Se creó o cambió de estado una separación. Publicado en /topic/separaciones */
public record WsSeparacionEvent(Long separacionId, String status) {}
