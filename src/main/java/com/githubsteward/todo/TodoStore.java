package com.githubsteward.todo;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

public interface TodoStore extends JpaRepository<Todo, Long> {
    List<Todo> findAllByRunIdOrderByIdAsc(long runId);
    Optional<Todo> findByRunIdAndId(long runId, long id);
}
