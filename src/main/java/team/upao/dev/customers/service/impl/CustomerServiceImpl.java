package team.upao.dev.customers.service.impl;

import org.springframework.data.domain.Limit;
import team.upao.dev.common.utils.SearchText;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import team.upao.dev.customers.dto.CustomerRequestRequestDto;
import team.upao.dev.customers.dto.CustomerResponseDto;
import team.upao.dev.customers.enums.DocumentType;
import team.upao.dev.customers.mapper.CustomerMapper;
import team.upao.dev.customers.model.CustomerModel;
import team.upao.dev.customers.repository.ICustomerRepository;
import team.upao.dev.customers.service.CustomerService;
import team.upao.dev.common.dto.PaginationRequestDto;
import team.upao.dev.common.dto.PaginationResponseDto;
import team.upao.dev.common.utils.PaginationUtils;
import team.upao.dev.integrations.factiliza.service.FactilizaService;
import team.upao.dev.exceptions.DuplicateResourceException;
import team.upao.dev.exceptions.ResourceNotFoundException;

import java.util.List;

@Slf4j
@Service
@RequiredArgsConstructor
public class CustomerServiceImpl implements CustomerService {
    private static final Limit MAX_RESULTS = Limit.of(50);
    private final ICustomerRepository customerRepository;
    private final CustomerMapper customerMapper;
    private final FactilizaService factilizaService;

    /** Id que no tiene ningún cliente guardado. */
    private static final long NEW = -1;
    /** Relleno que ponían las versiones anteriores del frontend cuando el cliente no daba su teléfono. */
    private static final String PLACEHOLDER_PHONE = "999000000";

    private static String orNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    /** El teléfono es opcional; si se indica, no puede ser el de otra persona. */
    private String freePhone(String value, long id) {
        String phone = orNull(value);
        if (phone == null || phone.equals("+51") || phone.endsWith(PLACEHOLDER_PHONE)) return null;
        customerRepository.findPersonNamesByPhone(phone, id).stream().findFirst().ifPresent(name -> {
            throw new DuplicateResourceException("El teléfono " + phone + " ya es de " + name + ". Déjalo vacío si lo comparten");
        });
        return phone;
    }

    private void requireFreeDocument(String document, long id) {
        customerRepository.findFirstByDocumentNumberAndIdNot(document, id).ifPresent(other -> {
            throw new DuplicateResourceException("Ya existe un cliente con el documento " + document + ": "
                    + other.getName() + (other.getLastname() == null ? "" : " " + other.getLastname()));
        });
    }

    @Override
    public void requireVerifiedDocument(CustomerModel customer) {
        if (orNull(customer.getDocumentNumber()) != null && !customer.isDocumentVerified()) {
            throw new IllegalArgumentException("Falta consultar el documento " + customer.getDocumentNumber() + " de "
                    + customer.getName() + ". Consúltalo al elegir el cliente, o quítalo para usar solo su nombre");
        }
    }

    private DocumentType choiceDocumentType(String documentNumber) {
        if (documentNumber.length() == 8) {
            return DocumentType.DNI;
        } else if (documentNumber.length() == 11) {
            return DocumentType.RUC;
        } else {
            throw new IllegalArgumentException("El documento debe ser un DNI de 8 dígitos o un RUC de 11");
        }
    }

    @Override
    public CustomerResponseDto create(CustomerRequestRequestDto clientRequestDto) {
        CustomerModel customerModel = customerMapper.toModel(clientRequestDto);
        customerModel.setEmail(orNull(clientRequestDto.getEmail()));
        customerModel.setPhone(freePhone(clientRequestDto.getPhone(), NEW));
        customerModel.setDocumentNumber(orNull(clientRequestDto.getDocumentNumber()));
        if (customerModel.getDocumentNumber() != null) {
            customerModel.setDocumentType(this.choiceDocumentType(customerModel.getDocumentNumber()));
            requireFreeDocument(customerModel.getDocumentNumber(), NEW);
            customerModel.setDocumentVerified(factilizaService.wasConsulted(customerModel.getDocumentNumber()));
        }

        return customerMapper.toDto(customerRepository.save(customerModel));
    }

    @Override
    public PaginationResponseDto<CustomerResponseDto> findAll(PaginationRequestDto requestDto) {
        final Pageable pageable = PaginationUtils.getPageable(requestDto);
        final Page<CustomerModel> entities = customerRepository.findAll(pageable);
        final List<CustomerResponseDto> entitiesDto = customerMapper.toDto(entities.getContent());
        return new PaginationResponseDto<>(
                entitiesDto,
                entities.getTotalPages(),
                entities.getTotalElements(),
                entities.getSize(),
                entities.getNumber() + 1,
                entities.isEmpty()
        );
    }

    @Override
    public CustomerResponseDto findById(Long id) {
        CustomerModel client = this.customerRepository
                .findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Client not found with id: " + id));
        return customerMapper.toDto(client);
    }

    @Override
    public CustomerModel findModelById(Long id) {
        return this.customerRepository
                .findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Client not found with id: " + id));
    }

    @Override
    public CustomerResponseDto update(Long id, CustomerRequestRequestDto clientRequestDto) {
        CustomerModel client = this.findModelById(id);

        client.setName(clientRequestDto.getName());
        client.setLastname(clientRequestDto.getLastname());
        client.setEmail(orNull(clientRequestDto.getEmail()));
        client.setPhone(freePhone(clientRequestDto.getPhone(), id));

        String document = orNull(clientRequestDto.getDocumentNumber());
        if (document != null) {
            boolean unchanged = document.equals(client.getDocumentNumber());
            if (!unchanged) {
                client.setDocumentType(this.choiceDocumentType(document));
                requireFreeDocument(document, id);
                client.setDocumentNumber(document);
            }
            client.setDocumentVerified(unchanged && client.isDocumentVerified() || factilizaService.wasConsulted(document));
        } else if (clientRequestDto.getDocumentNumber() != null) {
            // Vacío lo quita; sin indicarlo se conserva
            client.setDocumentNumber(null);
            client.setDocumentType(null);
            client.setDocumentVerified(false);
        }
        if (clientRequestDto.getDepartment() != null) client.setDepartament(clientRequestDto.getDepartment());
        if (clientRequestDto.getProvince() != null)   client.setProvince(clientRequestDto.getProvince());
        if (clientRequestDto.getDistrict() != null)   client.setDistrict(clientRequestDto.getDistrict());
        if (clientRequestDto.getCompleteAddress() != null) client.setCompleteAddress(clientRequestDto.getCompleteAddress());

        return customerMapper.toDto(customerRepository.save(client));
    }

    @Override
    public CustomerResponseDto partialUpdate(Long aLong, CustomerResponseDto dto) {
        return null;
    }

    @Override
    public String delete(Long id) {
        CustomerModel customer = findModelById(id);
        try {
            customerRepository.delete(customer);
            customerRepository.flush();
            return "Client with id " + id + " deleted successfully";
        } catch (DataIntegrityViolationException e) {
            throw new IllegalStateException("El cliente tiene registros asociados y no puede eliminarse");
        }
    }

    @Override
    public CustomerResponseDto findByEmail(String email) {
        CustomerModel client = customerRepository
                .findFirstByEmailOrderById(email)
                .orElseThrow(() -> new ResourceNotFoundException("Client not found with email: " + email));

        return customerMapper.toDto(client);
    }

    @Override
    public CustomerResponseDto findByPhone(String phone) {
        CustomerModel client = customerRepository
                .findByPhone(phone)
                .orElseThrow(() -> new ResourceNotFoundException("Client not found with phone: " + phone));

        return customerMapper.toDto(client);
    }

    @Override
    public List<CustomerResponseDto> findByDocument(String document) {
        return customerMapper.toDto(customerRepository.findByDocumentNumberContaining(document, MAX_RESULTS));
    }

    @Override
    public List<CustomerResponseDto> search(String text) {
        return customerMapper.toDto(customerRepository.search(SearchText.contains(text), MAX_RESULTS));
    }
}
