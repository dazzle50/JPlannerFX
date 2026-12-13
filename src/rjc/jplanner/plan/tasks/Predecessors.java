/**************************************************************************
 *  Copyright (C) 2026 by Richard Crook                                   *
 *  https://github.com/dazzle50/JPlannerFX                                *
 *                                                                        *
 *  This program is free software: you can redistribute it and/or modify  *
 *  it under the terms of the GNU General Public License as published by  *
 *  the Free Software Foundation, either version 3 of the License, or     *
 *  (at your option) any later version.                                   *
 *                                                                        *
 *  This program is distributed in the hope that it will be useful,       *
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of        *
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the         *
 *  GNU General Public License for more details.                          *
 *                                                                        *
 *  You should have received a copy of the GNU General Public License     *
 *  along with this program.  If not, see http://www.gnu.org/licenses/    *
 **************************************************************************/

package rjc.jplanner.plan.tasks;

import java.lang.ref.WeakReference;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.StringJoiner;
import java.util.function.BiConsumer;
import java.util.function.IntConsumer;
import java.util.regex.Pattern;

import rjc.jplanner.plan.TimeSpan;
import rjc.jplanner.plan.tasks.Dependency.DependencyType;

/*************************************************************************************************/
/********************** Task predecessors shows dependencies on other tasks **********************/
/*************************************************************************************************/

public class Predecessors
{
  private static final Pattern WHITESPACE = Pattern.compile( "\\s+" ); // whitespace allowed within a link

  private Dependency[]         m_dependencies;                         // dependencies in entry order
  private WeakReference<Tasks> m_weakTasks;                            // weak reference to tasks for toString()

  /**************************************** constructor ******************************************/
  private Predecessors( Tasks tasks )
  {
    // constructor is private to force use of static parse method, which validates predecessor text and sets up weak reference to tasks
    m_weakTasks = new WeakReference<>( tasks );
  }

  /******************************************* parse *********************************************/
  public static Predecessors parse( String text, Tasks tasks )
  {
    // validate edited predecessor text as a single field
    return parse( text, tasks, row ->
    {
    }, null );
  }

  /******************************************* parse *********************************************/
  public static Predecessors parse( String text, Tasks tasks, IntConsumer checkTarget,
      BiConsumer<String, String> rejected )
  {
    // load links independently when a rejection handler is supplied
    if ( tasks == null )
      throw new IllegalArgumentException( "Tasks cannot be null when parsing predecessors" );

    if ( text == null || text.isBlank() )
      return null;

    var parts = text.split( "," );
    var predecessors = new Predecessors( tasks );
    predecessors.m_dependencies = new Dependency[parts.length];

    // remember only valid links, so an invalid token cannot reserve its target
    var seenTasks = new HashSet<Task>();
    var whitespace = WHITESPACE.matcher( "" );
    var count = 0;

    for ( var part : parts )
    {
      var token = part.trim();
      if ( token.isEmpty() )
        continue;

      try
      {
        var partText = whitespace.reset( token ).replaceAll( "" );
        var rowEnd = 0;
        while ( rowEnd < partText.length() && Character.isDigit( partText.charAt( rowEnd ) ) )
          rowEnd++;

        if ( rowEnd == 0 )
          throw new IllegalArgumentException( "Missing task number in predecessor: " + partText );

        int row = Integer.parseInt( partText, 0, rowEnd, 10 );
        if ( row >= tasks.size() )
          throw new IllegalArgumentException( "Invalid task number: " + row );
        checkTarget.accept( row );
        var task = tasks.get( row );
        if ( task.isBlank() )
          throw new IllegalArgumentException( "Task " + row + " is blank" );
        var dependency = parseDependency( partText, rowEnd, task );
        if ( !seenTasks.add( task ) )
          throw new IllegalArgumentException( "Duplicate predecessor task: " + row );
        predecessors.m_dependencies[count++] = dependency;
      }
      catch ( IllegalArgumentException failure )
      {
        if ( rejected == null )
          throw failure;
        rejected.accept( token, failure.getMessage() );
      }
    }

    if ( count == 0 )
      return null;

    // trim skipped tokens from the backing array
    if ( count < predecessors.m_dependencies.length )
      predecessors.m_dependencies = Arrays.copyOf( predecessors.m_dependencies, count );

    return predecessors;
  }

  /*************************************** parseDependency ***************************************/
  private static Dependency parseDependency( String part, int index, Task task )
  {
    // read the optional dependency type and signed lag using the task editor's syntax
    DependencyType type = DependencyType.FS;
    if ( index + 1 < part.length() )
    {
      char first = Character.toUpperCase( part.charAt( index ) );
      char second = Character.toUpperCase( part.charAt( index + 1 ) );
      if ( ( first == 'S' || first == 'F' ) && ( second == 'S' || second == 'F' ) )
      {
        type = first == 'S' ? ( second == 'S' ? DependencyType.SS : DependencyType.SF )
            : ( second == 'S' ? DependencyType.FS : DependencyType.FF );
        index += 2;
      }
    }

    if ( index == part.length() )
      return new Dependency( task, type, 0, TimeSpan.Unit.DAYS );

    char sign = part.charAt( index );
    if ( sign == 'S' || sign == 'F' || sign == 's' || sign == 'f' )
      throw new IllegalArgumentException( "Incomplete dependency type in predecessor: " + part );
    if ( sign != '+' && sign != '-' )
      throw new IllegalArgumentException( "Missing lead/lag number sign: " + part );
    if ( index + 1 == part.length() )
      return new Dependency( task, type, 0, TimeSpan.Unit.DAYS );

    // scan the decimal separately so exponent notation cannot be confused with the unit
    int unitIndex = index + 1;
    while ( unitIndex < part.length()
        && ( Character.isDigit( part.charAt( unitIndex ) ) || part.charAt( unitIndex ) == '.' ) )
      unitIndex++;

    if ( unitIndex == index + 1 )
      throw new IllegalArgumentException( "Invalid lead/lag number in predecessor: " + part );
    if ( unitIndex == part.length() )
      throw new IllegalArgumentException( "Missing lead/lag units in predecessor: " + part );

    var unit = TimeSpan.Unit.fromChar( part.charAt( unitIndex ) );
    if ( unit == null || unitIndex + 1 != part.length() )
      throw new IllegalArgumentException( "Invalid lead/lag units in predecessor: " + part );

    // a bare decimal point denotes zero, as in the existing editor syntax
    double lag = unitIndex == index + 2 && part.charAt( index + 1 ) == '.' ? 0
        : Double.parseDouble( part.substring( index, unitIndex ) );
    long hundredths = Math.round( lag * 100 );
    if ( hundredths < Integer.MIN_VALUE || hundredths > Integer.MAX_VALUE )
      throw new IllegalArgumentException( "Lead/lag is out of range in predecessor: " + part );
    return new Dependency( task, type, (int) hundredths, unit );
  }

  /******************************************* retain ********************************************/
  Predecessors retain( Dependency[] dependencies, int count )
  {
    // build the repaired field with the same row lookup used by the original field
    if ( count == 0 )
      return null;
    var repaired = new Predecessors( m_weakTasks.get() );
    repaired.m_dependencies = Arrays.copyOf( dependencies, count );
    return repaired;
  }

  /*************************************** withoutTasks ******************************************/
  public static Predecessors withoutTasks( Predecessors predecessors, Collection<Task> tasksToRemove )
  {
    // returns a new Predecessors object with any dependencies that reference the removed tasks removed, or null if no dependencies remain
    if ( predecessors == null || tasksToRemove == null || tasksToRemove.isEmpty() )
      return predecessors;

    var tasks = predecessors.m_weakTasks.get();

    for ( var dep : predecessors.m_dependencies )
      if ( tasksToRemove.contains( dep.task ) )
      {
        var newPreds = new Predecessors( tasks );
        var newDeps = new ArrayList<Dependency>();

        for ( var d : predecessors.m_dependencies )
          if ( !tasksToRemove.contains( d.task ) )
            newDeps.add( d );

        if ( newDeps.isEmpty() )
          return null;

        newPreds.m_dependencies = newDeps.toArray( new Dependency[0] );
        return newPreds;
      }

    return predecessors; // no dependencies reference the removed tasks, so return the original Predecessors object
  }

  /************************************* hasCircularReference ************************************/
  public boolean hasCircularReference( Task task )
  {
    // check whether the proposed links reach this task, visiting each predecessor identity once
    if ( m_dependencies == null || task == null )
      return false;

    var visited = Collections.newSetFromMap( new IdentityHashMap<Task, Boolean>() );
    var pending = new ArrayDeque<Predecessors>();
    pending.push( this );
    while ( !pending.isEmpty() )
    {
      for ( var link : pending.pop().m_dependencies )
      {
        var predecessor = link.task;
        if ( predecessor == task )
          return true;

        // converging paths share the same continuation, and long chains fit on the explicit stack
        var earlier = predecessor.getPredecessors();
        if ( earlier != null && visited.add( predecessor ) )
          pending.push( earlier );
      }
    }

    return false;
  }

  /******************************************* size **********************************************/
  public int size()
  {
    return m_dependencies == null ? 0 : m_dependencies.length;
  }

  /******************************************** get **********************************************/
  public Dependency get( int index )
  {
    // return the dependency at the specified position
    return m_dependencies[index];
  }

  /****************************************** toString *******************************************/
  @Override
  public String toString()
  {
    // predecessors string is comma-separated list
    var tasks = m_weakTasks.get();
    var sj = new StringJoiner( ", " );

    if ( m_dependencies != null )
      for ( var pred : m_dependencies )
        sj.add( pred.toString( tasks ) );

    return sj.toString();
  }

  /****************************************** toSavedText ****************************************/
  public String toSavedText( Map<Task, Integer> rows )
  {
    // write each predecessor by identity using the shared snapshot of saved rows
    var text = new StringBuilder();
    for ( var dependency : m_dependencies )
    {
      Integer row = rows.get( dependency.task );
      if ( row == null || dependency.task.isBlank() )
        throw new IllegalStateException( "Predecessor is not a saved task" );
      if ( !text.isEmpty() )
        text.append( ", " );
      dependency.appendTo( text, row, true );
    }
    return text.toString();
  }

}
